package com.tencent.qqnt.patch.modules.misc.storage;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.storage.StorageCleaner.CleanSummary;
import com.tencent.qqnt.patch.modules.misc.storage.StorageCleaner.CleanTarget;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DirNode;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupGroup;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupPatternStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.OfficialStats;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanOptions;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanResult;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistSnapshot;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ThemeHelper;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class StorageAnalyzerDialog {

    private static final String TAG = StorageModels.TAG;

    private static final int TAB_OVERVIEW = 0;
    private static final int TAB_DIRS = 1;
    private static final int TAB_CLEAN = 2;
    private static final int TAB_DUP = 3;
    private static final int TAB_LARGE = 4;
    private static final int TAB_WL = 5;

    private static final int DIR_MODE_BROWSE = 0;
    private static final int DIR_MODE_HOT_SELF = 1;
    private static final int DIR_MODE_HOT_TOTAL = 2;

    private static final long[] DUP_THRESHOLDS = new long[]{4096L, 16384L, 65536L, 1048576L};
    private static final String[] DUP_LABELS = new String[]{"4KB", "16KB", "64KB", "1MB"};
    private static final int[] CLEAN_AGE_DAYS = new int[]{0, 7, 30, 90};
    private static final String[] CLEAN_AGE_LABELS = new String[]{"全部", ">7天", ">30天", ">90天"};

    // 进程内会话缓存：关闭弹窗再打开秒级恢复原状态与浏览位置
    private static ScanResult sCachedResult;
    private static ScanOptions sCachedOptions;
    private static int sCachedThresholdIndex = 0;
    private static int sCachedTab = TAB_OVERVIEW;
    private static int sCachedDirMode = DIR_MODE_BROWSE;
    private static String sCachedBrowsingNormPath;
    private static List<CleanTarget> sCachedCleanTargets;
    private static boolean sCachedCleanStatsLoaded = false;
    private static int sCachedCleanAgeIdx = 0;
    private static Set<String> sCachedExpandedDupHashes;

    private final Activity activity;
    private final boolean isNight;
    private final int bgColor, cardBgColor, subCardBgColor, textColor, subTextColor, strokeColor;
    private final int accentColor = Color.parseColor("#007AFF");
    private final int greenColor = Color.parseColor("#34C759");
    private final int orangeColor, dangerColor;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger taskGen = new AtomicInteger(0);
    private AtomicBoolean cancelFlag = null;

    private final ScanOptions options;
    private int thresholdIndex;
    private int currentTab;
    private int dirMode;
    private int cleanAgeIdx;
    private boolean busy = false;
    private boolean cleanStatsLoaded;
    private boolean optionsExpanded;
    private long lastBackPressMs = 0L;

    private ScanResult lastResult = null;
    private DirNode browsingNode = null;
    private List<CleanTarget> cleanTargets = null;
    private final Set<String> expandedDupHashes = new HashSet<>();

    private Dialog dialog;
    private TextView tvStatus, btnToggleOpts, btnScan, btnExport, btnCopy, btnThreshold;
    private TextView chkPublicBox, chkAnonBox, chkDupBox;
    private LinearLayout optionsPanel, progressPanel, contentContainer;
    private TextView tvProgressPhase, tvProgressStats, tvProgressPath;
    private ScrollView contentScroll;
    private TextView[] tabViews;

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

        this.options = sCachedOptions != null ? sCachedOptions.copy() : new ScanOptions();
        this.thresholdIndex = Math.max(0, Math.min(DUP_THRESHOLDS.length - 1, sCachedThresholdIndex));
        this.options.minDupBytes = DUP_THRESHOLDS[this.thresholdIndex];
        this.currentTab = sCachedTab;
        this.dirMode = sCachedDirMode;
        this.cleanTargets = sCachedCleanTargets;
        this.cleanStatsLoaded = sCachedCleanStatsLoaded;
        this.cleanAgeIdx = Math.max(0, Math.min(CLEAN_AGE_DAYS.length - 1, sCachedCleanAgeIdx));
        if (sCachedExpandedDupHashes != null) {
            this.expandedDupHashes.addAll(sCachedExpandedDupHashes);
        }
        if (sCachedResult != null) {
            this.lastResult = sCachedResult;
            this.browsingNode = resolveRestoredDir(this.lastResult, sCachedBrowsingNormPath);
            this.optionsExpanded = false;
        } else {
            this.optionsExpanded = true;
        }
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
        dialog = new Dialog(activity, theme) {
            @Override
            public void onBackPressed() {
                handleBackPressed();
            }
        };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);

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
        contentContainer.setPadding(dp(12f), dp(8f), dp(12f), dp(24f));
        contentScroll.addView(contentContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setOnDismissListener(d -> {
            saveSessionState();
            taskGen.incrementAndGet();
            if (cancelFlag != null) cancelFlag.set(true);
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

        refreshOptionsPanelVisibility();
        refreshTabStyle();

        if (lastResult != null) {
            setSecondaryEnabled(true);
            btnScan.setText("重新扫描");
            tvStatus.setText(formatResultStatus(lastResult, true));
        } else {
            setSecondaryEnabled(false);
            loadDiskCacheAsync();
        }

        if (currentTab == TAB_CLEAN && !cleanStatsLoaded && !busy) {
            refreshCleanTargets();
        } else {
            renderCurrentTab();
        }
        dialog.show();
    }

    private void handleBackPressed() {
        if (currentTab == TAB_DIRS) {
            if (dirMode != DIR_MODE_BROWSE) {
                dirMode = DIR_MODE_BROWSE;
                renderCurrentTab();
                scrollTop();
                return;
            }
            if (browsingNode != null && browsingNode.parent != null) {
                browsingNode = browsingNode.parent;
                renderCurrentTab();
                scrollTop();
                return;
            }
        }
        if (currentTab != TAB_OVERVIEW) {
            currentTab = TAB_OVERVIEW;
            refreshTabStyle();
            renderCurrentTab();
            scrollTop();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPressMs > 2000L) {
            lastBackPressMs = now;
            ToastHelper.show(activity, busy
                    ? "正在执行任务，再按一次返回将取消并关闭"
                    : "再按一次返回键关闭界面");
            return;
        }
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void saveSessionState() {
        sCachedResult = lastResult;
        sCachedOptions = options.copy();
        sCachedThresholdIndex = thresholdIndex;
        sCachedTab = currentTab;
        sCachedDirMode = dirMode;
        sCachedBrowsingNormPath = browsingNode != null ? browsingNode.normPath : null;
        sCachedCleanTargets = cleanTargets;
        sCachedCleanStatsLoaded = cleanStatsLoaded;
        sCachedCleanAgeIdx = cleanAgeIdx;
        sCachedExpandedDupHashes = new HashSet<>(expandedDupHashes);
    }

    private void loadDiskCacheAsync() {
        final int gen = taskGen.get();
        tvStatus.setText("正在检查历史扫描记录...");
        runWorker("zzz-storage-cache-load", () -> {
            ScanResult loaded = StorageCache.loadFromDisk(activity.getApplicationContext());
            mainHandler.post(() -> {
                if (!isUiAlive() || gen != taskGen.get() || lastResult != null || busy) return;
                if (loaded == null) {
                    tvStatus.setText("管理存储空间 (扫描结果自动保存)");
                    return;
                }
                lastResult = loaded;
                sCachedResult = loaded;
                if (loaded.options != null) {
                    options.includePublicTencent = loaded.options.includePublicTencent;
                    options.detectDuplicates = loaded.options.detectDuplicates;
                    options.minDupBytes = loaded.options.minDupBytes;
                    options.anonymizeExport = loaded.options.anonymizeExport;
                    thresholdIndex = findThresholdIndex(options.minDupBytes);
                    syncControlWidgets();
                }
                browsingNode = resolveRestoredDir(loaded, sCachedBrowsingNormPath);
                optionsExpanded = false;
                refreshOptionsPanelVisibility();
                setSecondaryEnabled(true);
                btnScan.setText("重新扫描");
                tvStatus.setText(formatResultStatus(loaded, true));
                if (currentTab != TAB_CLEAN) {
                    renderCurrentTab();
                }
            });
        });
    }

    private static DirNode resolveRestoredDir(ScanResult res, String targetNormPath) {
        if (res == null) return null;
        if (targetNormPath != null && !targetNormPath.isEmpty()) {
            DirNode hit = res.nodeByNormPath.get(targetNormPath);
            if (hit != null) return hit;
        }
        return res.externalRoot != null ? res.externalRoot : res.internalRoot;
    }

    private static int findThresholdIndex(long bytes) {
        for (int i = 0; i < DUP_THRESHOLDS.length; i++) {
            if (DUP_THRESHOLDS[i] == bytes) return i;
        }
        return 0;
    }

    private static String formatResultStatus(ScanResult res, boolean fromCache) {
        String prefix;
        if (res.cancelled) {
            prefix = "已取消";
        } else if (fromCache) {
            prefix = "上次(" + StorageModels.formatDate(res.startedAtMs) + ")";
        } else {
            prefix = "完成";
        }
        return prefix + ": " + StorageModels.formatBytes(res.totalLogicalBytes)
                + " | " + res.totalFiles + " 文件 | "
                + String.format(Locale.US, "%.2fs", res.durationMs / 1000.0);
    }

    private View buildHeader() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(cardBgColor);
        bar.setPadding(dp(14f), dp(12f), dp(12f), dp(8f));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(activity);
        tvTitle.setText("存储空间分析");
        tvTitle.setTextSize(17f);
        tvTitle.getPaint().setFakeBoldText(true);
        tvTitle.setTextColor(textColor);
        col.addView(tvTitle);

        tvStatus = new TextView(activity);
        tvStatus.setText("管理存储空间 (扫描结果自动保存)");
        tvStatus.setTextSize(11f);
        tvStatus.setTextColor(subTextColor);
        tvStatus.setSingleLine(true);
        tvStatus.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvStatus);
        bar.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnToggleOpts = makeButton("选项", accentColor, subCardBgColor, strokeColor, v -> {
            optionsExpanded = !optionsExpanded;
            refreshOptionsPanelVisibility();
        });
        btnToggleOpts.setTextSize(11.5f);
        btnToggleOpts.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));
        LinearLayout.LayoutParams optLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        optLp.leftMargin = dp(8f);
        bar.addView(btnToggleOpts, optLp);

        TextView btnClose = makeButton("关闭", subTextColor, subCardBgColor, strokeColor, v -> {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        });
        btnClose.setTextSize(11.5f);
        btnClose.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = dp(6f);
        bar.addView(btnClose, closeLp);
        return bar;
    }

    private View buildControls() {
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(cardBgColor);
        panel.setPadding(dp(12f), dp(2f), dp(12f), dp(10f));

        optionsPanel = new LinearLayout(activity);
        optionsPanel.setOrientation(LinearLayout.VERTICAL);
        optionsPanel.setPadding(dp(10f), dp(8f), dp(10f), dp(8f));
        applyBox(optionsPanel, subCardBgColor, strokeColor, 9f);
        LinearLayout.LayoutParams opLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        opLp.bottomMargin = dp(8f);

        LinearLayout opt1 = new LinearLayout(activity);
        opt1.setOrientation(LinearLayout.HORIZONTAL);
        opt1.setGravity(Gravity.CENTER_VERTICAL);
        TextView[] pubHolder = new TextView[1];
        opt1.addView(makeToggleOption("包含 /sdcard/Tencent", options.includePublicTencent,
                checked -> options.includePublicTencent = checked, pubHolder),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chkPublicBox = pubHolder[0];
        TextView[] anonHolder = new TextView[1];
        opt1.addView(makeToggleOption("导出时隐藏账号", options.anonymizeExport,
                checked -> options.anonymizeExport = checked, anonHolder),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chkAnonBox = anonHolder[0];
        optionsPanel.addView(opt1);

        LinearLayout opt2 = new LinearLayout(activity);
        opt2.setOrientation(LinearLayout.HORIZONTAL);
        opt2.setGravity(Gravity.CENTER_VERTICAL);
        opt2.setPadding(0, dp(6f), 0, 0);
        TextView[] dupHolder = new TextView[1];
        opt2.addView(makeToggleOption("检测重复文件", options.detectDuplicates,
                checked -> options.detectDuplicates = checked, dupHolder),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chkDupBox = dupHolder[0];

        btnThreshold = new TextView(activity);
        btnThreshold.setText("大于 " + DUP_LABELS[thresholdIndex]);
        btnThreshold.setTextSize(11.5f);
        btnThreshold.setTextColor(accentColor);
        btnThreshold.setPadding(dp(10f), dp(4f), dp(10f), dp(4f));
        applyBox(btnThreshold, cardBgColor, strokeColor, 7f);
        btnThreshold.setOnClickListener(v -> {
            thresholdIndex = (thresholdIndex + 1) % DUP_THRESHOLDS.length;
            options.minDupBytes = DUP_THRESHOLDS[thresholdIndex];
            btnThreshold.setText("大于 " + DUP_LABELS[thresholdIndex]);
        });
        opt2.addView(btnThreshold);
        optionsPanel.addView(opt2);
        panel.addView(optionsPanel, opLp);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnScan = makeButton("开始扫描", Color.WHITE, accentColor, accentColor, v -> onScanOrCancelClick());
        btnScan.setPadding(0, dp(9f), 0, dp(9f));
        btnRow.addView(btnScan, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));

        btnExport = makeButton("导出报告", subTextColor, subCardBgColor, strokeColor, v -> onExportClick());
        btnExport.setPadding(0, dp(9f), 0, dp(9f));
        btnExport.setEnabled(false);
        LinearLayout.LayoutParams lpE = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpE.leftMargin = dp(8f);
        btnRow.addView(btnExport, lpE);

        btnCopy = makeButton("复制摘要", subTextColor, subCardBgColor, strokeColor, v -> onCopyClick());
        btnCopy.setPadding(0, dp(9f), 0, dp(9f));
        btnCopy.setEnabled(false);
        LinearLayout.LayoutParams lpC = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpC.leftMargin = dp(8f);
        btnRow.addView(btnCopy, lpC);
        panel.addView(btnRow);

        View div = new View(activity);
        div.setBackgroundColor(strokeColor);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dLp.topMargin = dp(10f);
        panel.addView(div, dLp);
        return panel;
    }

    private void refreshOptionsPanelVisibility() {
        if (optionsPanel != null) {
            optionsPanel.setVisibility(optionsExpanded ? View.VISIBLE : View.GONE);
        }
        if (btnToggleOpts != null) {
            btnToggleOpts.setText(optionsExpanded ? "收起选项" : "扫描选项");
        }
    }

    private void syncControlWidgets() {
        if (chkPublicBox != null) styleCheckBoxVisual(chkPublicBox, options.includePublicTencent, accentColor);
        if (chkAnonBox != null) styleCheckBoxVisual(chkAnonBox, options.anonymizeExport, accentColor);
        if (chkDupBox != null) styleCheckBoxVisual(chkDupBox, options.detectDuplicates, accentColor);
        if (btnThreshold != null) btnThreshold.setText("大于 " + DUP_LABELS[thresholdIndex]);
    }


    private View makeToggleOption(String label, boolean initial, BoolListener listener, TextView[] outBox) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2f), dp(6f), dp(2f));

        final TextView box = makeCheckBoxVisual(initial, accentColor);
        if (outBox != null && outBox.length > 0) outBox[0] = box;
        row.addView(box);

        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTextColor(textColor);
        tv.setSingleLine(true);
        tv.setPadding(dp(7f), 0, 0, 0);
        row.addView(tv);

        row.setOnClickListener(v -> {
            boolean next = !"✓".equals(box.getText().toString());
            styleCheckBoxVisual(box, next, accentColor);
            if (listener != null) listener.onChanged(next);
        });
        return row;
    }

    private View buildProgressPanel() {
        progressPanel = new LinearLayout(activity);
        progressPanel.setOrientation(LinearLayout.VERTICAL);
        progressPanel.setBackgroundColor(cardBgColor);
        progressPanel.setPadding(dp(12f), dp(2f), dp(12f), dp(8f));
        progressPanel.setVisibility(View.GONE);

        LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(10f), dp(8f), dp(10f), dp(8f));
        applyBox(inner, subCardBgColor, strokeColor, 9f);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall));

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
        inner.addView(top);

        tvProgressPath = new TextView(activity);
        tvProgressPath.setTextSize(10.5f);
        tvProgressPath.setTextColor(subTextColor);
        tvProgressPath.setSingleLine(true);
        tvProgressPath.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tvProgressPath.setPadding(0, dp(4f), 0, 0);
        inner.addView(tvProgressPath);

        progressPanel.addView(inner);
        return progressPanel;
    }

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(cardBgColor);
        bar.setPadding(dp(8f), dp(4f), dp(8f), dp(8f));

        String[] titles = new String[]{"概览", "目录", "清理", "重复", "大文件", "白名单"};
        tabViews = new TextView[titles.length];
        for (int i = 0; i < titles.length; i++) {
            final int idx = i;
            TextView tv = new TextView(activity);
            tv.setText(titles[i]);
            tv.setTextSize(11.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setPadding(dp(2f), dp(7f), dp(2f), dp(7f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(4f);
            tv.setOnClickListener(v -> switchTab(idx));
            tabViews[i] = tv;
            bar.addView(tv, lp);
        }
        return bar;
    }

    private void switchTab(int idx) {
        if (currentTab == idx) return;
        currentTab = idx;
        refreshTabStyle();
        if (idx == TAB_CLEAN && !cleanStatsLoaded && !busy) {
            refreshCleanTargets();
        } else {
            renderCurrentTab();
        }
        scrollTop();
    }

    private void refreshTabStyle() {
        if (tabViews == null) return;
        for (int i = 0; i < tabViews.length; i++) {
            boolean active = (i == currentTab);
            applyBox(tabViews[i], active ? accentColor : subCardBgColor,
                    active ? accentColor : strokeColor, 8f);
            tabViews[i].setTextColor(active ? Color.WHITE : subTextColor);
            tabViews[i].getPaint().setFakeBoldText(active);
        }
    }

    private void onScanOrCancelClick() {
        if (busy) {
            if (cancelFlag != null) cancelFlag.set(true);
            tvProgressPhase.setText("正在取消...");
            btnScan.setEnabled(false);
            return;
        }
        startScan();
    }

    private void startScan() {
        final int gen = taskGen.incrementAndGet();
        final AtomicBoolean flag = new AtomicBoolean(false);
        cancelFlag = flag;
        final ScanOptions snap = options.copy();
        setBusy(true, "准备扫描...");

        runWorker("zzz-storage-scan", () -> {
            ScanResult res;
            try {
                res = StorageScanner.runFullAnalysis(activity.getApplicationContext(), snap, flag,
                        (phase, files, bytes, path) -> postProgress(gen, phase,
                                files > 0L ? (files + " 文件 / " + StorageModels.formatBytes(bytes)) : "", path));
            } catch (Throwable t) {
                PLog.e(TAG, "扫描异常", t);
                mainHandler.post(() -> {
                    if (!isUiAlive() || gen != taskGen.get()) return;
                    setBusy(false, "");
                    ToastHelper.showError(activity, "扫描异常: " + t.getMessage());
                });
                return;
            }
            if (!res.cancelled) {
                StorageCache.saveToDisk(activity.getApplicationContext(), res);
            }
            mainHandler.post(() -> {
                if (!isUiAlive() || gen != taskGen.get()) return;
                setBusy(false, "");
                lastResult = res;
                sCachedResult = res;
                sCachedOptions = snap.copy();
                sCachedThresholdIndex = thresholdIndex;
                cleanStatsLoaded = false;
                sCachedCleanStatsLoaded = false;
                expandedDupHashes.clear();
                browsingNode = res.externalRoot != null ? res.externalRoot : res.internalRoot;
                optionsExpanded = false;
                refreshOptionsPanelVisibility();
                setSecondaryEnabled(true);
                tvStatus.setText(formatResultStatus(res, false));
                renderCurrentTab();
                scrollTop();
            });
        });
    }

    private void refreshCleanTargets() {
        if (cleanTargets == null) {
            cleanTargets = StorageCleaner.buildTargets(activity.getApplicationContext());
        }
        final int gen = taskGen.incrementAndGet();
        final AtomicBoolean flag = new AtomicBoolean(false);
        cancelFlag = flag;
        final int ageDays = CLEAN_AGE_DAYS[cleanAgeIdx];
        setBusy(true, "统计可清理项...");

        runWorker("zzz-storage-clean-stat", () -> {
            StorageCleaner.refreshStats(activity.getApplicationContext(), cleanTargets, ageDays, flag,
                    (phase, files, bytes, path) -> postProgress(gen, phase, "", path));
            mainHandler.post(() -> {
                if (!isUiAlive() || gen != taskGen.get()) return;
                cleanStatsLoaded = true;
                sCachedCleanTargets = cleanTargets;
                sCachedCleanStatsLoaded = true;
                sCachedCleanAgeIdx = cleanAgeIdx;
                setBusy(false, "");
                renderCurrentTab();
            });
        });
    }

    private void confirmAndExecuteClean() {
        if (busy || cleanTargets == null) return;
        int selectedCount = 0;
        long totalBytes = 0L;
        StringBuilder names = new StringBuilder();
        for (CleanTarget t : cleanTargets) {
            if (!t.selected) continue;
            selectedCount++;
            totalBytes += t.matchedBytes;
            if (names.length() > 0) names.append("、");
            names.append(t.title);
        }
        if (selectedCount == 0) {
            ToastHelper.show(activity, "请先勾选要清理的项目");
            return;
        }
        final int selCount = selectedCount;
        final long estBytes = totalBytes;
        final int ageDays = CLEAN_AGE_DAYS[cleanAgeIdx];

        SettingDialogBuilder.build(activity, "确认清理")
                .setSubTitle("已选 " + selCount + " 项 | 时间范围: " + CLEAN_AGE_LABELS[cleanAgeIdx]
                        + "，预计腾出 " + StorageModels.formatBytes(estBytes))
                .addTip("即将删除：" + names, null)
                .setNegativeButton("取消", null)
                .setPositiveButton("开始清理", d -> {
                    d.dismiss();
                    runClean(ageDays);
                })
                .show();
    }

    private void runClean(int ageDays) {
        final int gen = taskGen.incrementAndGet();
        final AtomicBoolean flag = new AtomicBoolean(false);
        cancelFlag = flag;
        setBusy(true, "正在清理...");

        runWorker("zzz-storage-clean-exec", () -> {
            CleanSummary sum = StorageCleaner.executeClean(
                    activity.getApplicationContext(), cleanTargets, ageDays, flag,
                    (phase, files, bytes, path) -> postProgress(gen, phase,
                            "已清 " + files + " / " + StorageModels.formatBytes(bytes), path));
            StorageCleaner.refreshStats(activity.getApplicationContext(), cleanTargets, ageDays, flag, null);
            mainHandler.post(() -> {
                if (!isUiAlive() || gen != taskGen.get()) return;
                setBusy(false, "");
                cleanStatsLoaded = true;
                sCachedCleanTargets = cleanTargets;
                sCachedCleanStatsLoaded = true;
                String msg = (sum.cancelled ? "已取消清理" : "清理完成")
                        + ": 释放 " + StorageModels.formatBytes(sum.freedBytes)
                        + " (" + sum.deletedFiles + " 文件, " + sum.deletedDirs + " 空目录)";
                tvStatus.setText(msg);
                ToastHelper.showSuccess(activity, msg);
                showCleanSummaryDialog(sum);
                renderCurrentTab();
            });
        });
    }

    private void showCleanSummaryDialog(CleanSummary sum) {
        StringBuilder sb = new StringBuilder();
        sb.append("释放空间: ").append(StorageModels.formatBytes(sum.freedBytes)).append('\n');
        sb.append("删除文件: ").append(sum.deletedFiles)
                .append(" | 空目录: ").append(sum.deletedDirs)
                .append(" | 失败: ").append(sum.failedCount).append('\n');
        if (sum.skippedProtected > 0L || sum.skippedSymlinks > 0L) {
            sb.append("保护跳过: ").append(sum.skippedProtected)
                    .append(" | 符号链接跳过: ").append(sum.skippedSymlinks).append('\n');
        }
        sb.append('\n');
        for (String line : sum.details) sb.append("- ").append(line).append('\n');
        SettingDialogBuilder.build(activity, sum.cancelled ? "清理已中断" : "清理结果")
                .addTip(sb.toString().trim(), null)
                .setPositiveButton("确定", null)
                .show();
    }

    private void onExportClick() {
        if (lastResult == null) return;
        final ScanResult snap = lastResult;
        final boolean anon = options.anonymizeExport;
        btnExport.setEnabled(false);
        btnExport.setText("导出中...");
        runWorker("zzz-storage-export", () -> {
            try {
                File out = StorageReportWriter.exportReport(activity.getApplicationContext(), snap, anon);
                mainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    btnExport.setEnabled(true);
                    btnExport.setText("导出报告");
                    UiUtils.copyToClipboard(activity, "qq_storage_report_path", out.getAbsolutePath());
                    ToastHelper.showSuccess(activity, "已导出并复制路径: " + out.getName());
                    tvStatus.setText("报告已保存: " + out.getAbsolutePath());
                });
            } catch (Throwable t) {
                PLog.e(TAG, "导出失败", t);
                mainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    btnExport.setEnabled(true);
                    btnExport.setText("导出报告");
                    ToastHelper.showError(activity, "导出失败: " + t.getMessage());
                });
            }
        });
    }

    private void onCopyClick() {
        if (lastResult == null) return;
        try {
            String summary = StorageReportWriter.buildReportText(lastResult, options.anonymizeExport, true);
            UiUtils.copyToClipboard(activity, "qq_storage_summary", summary);
            ToastHelper.showSuccess(activity, "已复制摘要");
        } catch (Throwable t) {
            ToastHelper.showError(activity, "复制失败: " + t.getMessage());
        }
    }

    private void renderCurrentTab() {
        contentContainer.removeAllViews();
        if (currentTab == TAB_CLEAN) {
            renderCleanTab();
            return;
        }
        if (lastResult == null) {
            LinearLayout card = makeCard();
            card.addView(makeTitle("使用说明"));
            card.addView(makeBody(
                    "1. 点击“开始扫描”分析占用分布与重复文件，扫描结果会自动保存\n"
                            + "2. 需要释放空间可直接进入“清理”页；“目录”页支持查看文件头 256 字节\n"
                            + "3. 数据库、配置、去签包、QQfile_recv、语音、聊天图片和短视频默认保留\n"
                            + "4. 原生返回键将逐级回到上级目录或概览页，不会误触直接退出"
            ));
            TextView btnGoClean = makeButton("直接前往空间清理", Color.WHITE, greenColor, greenColor,
                    v -> switchTab(TAB_CLEAN));
            btnGoClean.setPadding(0, dp(9f), 0, dp(9f));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(10f);
            card.addView(btnGoClean, bLp);
            contentContainer.addView(card);
            return;
        }
        switch (currentTab) {
            case TAB_OVERVIEW: renderOverview(lastResult); break;
            case TAB_DIRS: renderDirs(lastResult); break;
            case TAB_DUP: renderDuplicates(lastResult); break;
            case TAB_LARGE: renderLargeFiles(lastResult); break;
            case TAB_WL: renderWhitelist(lastResult); break;
            default: renderOverview(lastResult); break;
        }
    }

    private void renderOverview(ScanResult res) {
        if (res.cancelled) {
            LinearLayout cWarn = makeCard();
            TextView tvWarn = makeBody("本次扫描在中途取消，以下统计数据不完整，建议重新扫描以获取准确占用。");
            tvWarn.setTextColor(orangeColor);
            cWarn.addView(tvWarn);
            contentContainer.addView(cWarn);
        }

        LinearLayout cQuick = makeCard();
        cQuick.addView(makeTitle("快捷操作"));
        LinearLayout qRow = new LinearLayout(activity);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnCleanQuick = makeButton("前往空间清理", Color.WHITE, greenColor, greenColor,
                v -> switchTab(TAB_CLEAN));
        btnCleanQuick.setTextSize(12f);
        btnCleanQuick.setPadding(0, dp(8f), 0, dp(8f));
        qRow.addView(btnCleanQuick, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (res.options != null && res.options.detectDuplicates) {
            TextView btnDupQuick = makeButton("重复可省 " + StorageModels.formatBytes(res.dupWastedBytes),
                    accentColor, subCardBgColor, strokeColor, v -> switchTab(TAB_DUP));
            btnDupQuick.setTextSize(12f);
            btnDupQuick.setPadding(0, dp(8f), 0, dp(8f));
            LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            qLp.leftMargin = dp(8f);
            qRow.addView(btnDupQuick, qLp);
        }
        cQuick.addView(qRow);
        contentContainer.addView(cQuick);

        LinearLayout cSys = makeCard();
        cSys.addView(makeTitle("手机与 QQ 占用"));
        OfficialStats off = res.official;
        cSys.addView(makeKv("设备", res.deviceInfo));
        cSys.addView(makeKv("QQ 版本", res.qqVersion));
        if (off.diskTotalBytes > 0L) {
            cSys.addView(makeKv("手机存储", "总 " + StorageModels.formatBytes(off.diskTotalBytes)
                    + " / 可用 " + StorageModels.formatBytes(off.diskFreeBytes)));
        }
        if (off.osStatsOk) {
            cSys.addView(makeKv("系统统计", StorageModels.formatBytes(off.osAppBytes)
                    + " / " + StorageModels.formatBytes(off.osDataBytes)
                    + " / " + StorageModels.formatBytes(off.osCacheBytes)));
        } else {
            cSys.addView(makeBody("StorageStats 读取失败: " + off.osError));
        }
        contentContainer.addView(cSys);

        LinearLayout cBd = makeCard();
        cBd.addView(makeTitle("QQ 自带统计"));
        if (off.bdInitialized) {
            cBd.addView(makeKv("总计 / 应用", StorageModels.formatBytes(off.bdQqTotal)
                    + " / " + StorageModels.formatBytes(off.bdAppSize)));
            cBd.addView(makeKv("聊天与文件", StorageModels.formatBytes(off.bdChatAndFile)));
            cBd.addView(makeKv("  文件 / 文字", StorageModels.formatBytes(off.bdChatFile)
                    + " / " + StorageModels.formatBytes(off.bdChatText)));
            cBd.addView(makeKv("缓存", StorageModels.formatBytes(off.bdCache)));
            cBd.addView(makeKv("其他数据", StorageModels.formatBytes(off.bdOtherData - off.bdAppSize)));
            long privateScanned = (res.internalRoot != null ? res.internalRoot.totalBytes : 0L)
                    + (res.externalRoot != null ? res.externalRoot.totalBytes : 0L);
            long diff = privateScanned - (off.bdQqTotal - off.bdAppSize);
            cBd.addView(makeKv("实扫与官方差值", StorageModels.formatSignedBytes(diff)));
        } else {
            cBd.addView(makeBody(off.bdNote));
        }
        contentContainer.addView(cBd);

        LinearLayout cScan = makeCard();
        cScan.addView(makeTitle("实际扫描结果"));
        cScan.addView(makeKv("扫描时间", StorageModels.formatDate(res.startedAtMs)));
        cScan.addView(makeKv("逻辑大小 / 分配块", StorageModels.formatBytes(res.totalLogicalBytes)
                + " / " + StorageModels.formatBytes(res.totalAllocBytes)));
        cScan.addView(makeKv("文件 / 目录数", res.totalFiles + " / " + res.totalDirs));
        if (res.internalRoot != null) {
            cScan.addView(makeKv("内部", StorageModels.formatBytes(res.internalRoot.totalBytes)
                    + " (" + res.internalRoot.fileCount + "文件)"));
        }
        if (res.externalRoot != null) {
            cScan.addView(makeKv("外部", StorageModels.formatBytes(res.externalRoot.totalBytes)
                    + " (" + res.externalRoot.fileCount + "文件)"));
        }
        cScan.addView(makeKv("Tencent", res.publicRoot != null
                ? StorageModels.formatBytes(res.publicRoot.totalBytes) + " (" + res.publicRoot.fileCount + "文件)"
                : res.publicNote));
        cScan.addView(makeBody("符号链接跳过: " + res.symlinkSkipped
                + " | 硬链接去重: " + res.hardlinkDeduped
                + " | 不可读: " + res.unreadableCount
                + " | 节点折叠: " + res.nodeCapHitCount));
        contentContainer.addView(cScan);

        LinearLayout cTag = makeCard();
        cTag.addView(makeTitle("按类别分布"));
        for (int i = 0; i < StorageModels.TAG_DISPLAY_NAMES.length; i++) {
            cTag.addView(makeBarRow(StorageModels.TAG_DISPLAY_NAMES[i],
                    StorageModels.formatBytes(res.tagBytes[i]) + " (" + res.tagFiles[i] + ")",
                    res.tagBytes[i], res.totalLogicalBytes, colorForTag(i)));
        }
        contentContainer.addView(cTag);

        LinearLayout cAge = makeCard();
        cAge.addView(makeTitle("按修改时间分布"));
        for (int i = 0; i < StorageModels.AGE_LABELS.length; i++) {
            int col = i >= 3 ? orangeColor : (i == 2 ? accentColor : greenColor);
            cAge.addView(makeBarRow(StorageModels.AGE_LABELS[i],
                    StorageModels.formatBytes(res.ageBytes[i]) + " (" + res.ageFiles[i] + ")",
                    res.ageBytes[i], res.totalLogicalBytes, col));
        }
        contentContainer.addView(cAge);

        LinearLayout cExt = makeCard();
        cExt.addView(makeTitle("常见文件类型"));
        List<Map.Entry<String, long[]>> exts = new ArrayList<>(res.extStats.entrySet());
        exts.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        for (int i = 0; i < Math.min(15, exts.size()); i++) {
            Map.Entry<String, long[]> e = exts.get(i);
            cExt.addView(makeBarRow(e.getKey(),
                    StorageModels.formatBytes(e.getValue()[0]) + " (" + e.getValue()[1] + ")",
                    e.getValue()[0], res.totalLogicalBytes, accentColor));
        }
        contentContainer.addView(cExt);
    }

    private void renderCleanTab() {
        if (cleanTargets == null) {
            cleanTargets = StorageCleaner.buildTargets(activity.getApplicationContext());
        }
        LinearLayout cProtect = makeCard();
        cProtect.addView(makeTitle("已跳过的内容"));
        cProtect.addView(makeBody("数据库、配置、so 库、zcraft、kme、k、QQfile_recv、语音、聊天图片和短视频默认不删"));
        contentContainer.addView(cProtect);

        LinearLayout cCtrl = makeCard();
        LinearLayout ageRow = new LinearLayout(activity);
        ageRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < CLEAN_AGE_LABELS.length; i++) {
            final int idx = i;
            boolean active = (cleanAgeIdx == idx);
            TextView chip = makeButton(CLEAN_AGE_LABELS[i], active ? Color.WHITE : subTextColor,
                    active ? accentColor : subCardBgColor, active ? accentColor : strokeColor, v -> {
                        if (busy || cleanAgeIdx == idx) return;
                        cleanAgeIdx = idx;
                        refreshCleanTargets();
                    });
            chip.setTextSize(11.5f);
            chip.setPadding(0, dp(6f), 0, dp(6f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(5f);
            ageRow.addView(chip, lp);
        }
        cCtrl.addView(ageRow);

        long selectedBytes = 0L;
        int selectedItems = 0;
        for (CleanTarget t : cleanTargets) {
            if (t.selected) {
                selectedItems++;
                selectedBytes += t.matchedBytes;
            }
        }
        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(8f);
        TextView btnRef = makeButton("刷新统计", accentColor, subCardBgColor, strokeColor, v -> {
            if (!busy) refreshCleanTargets();
        });
        btnRef.setPadding(0, dp(9f), 0, dp(9f));
        actRow.addView(btnRef, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnDo = makeButton("清理 " + StorageModels.formatBytes(selectedBytes),
                Color.WHITE, selectedItems > 0 ? dangerColor : subTextColor,
                selectedItems > 0 ? dangerColor : strokeColor, v -> confirmAndExecuteClean());
        btnDo.setPadding(0, dp(9f), 0, dp(9f));
        LinearLayout.LayoutParams doLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f);
        doLp.leftMargin = dp(8f);
        actRow.addView(btnDo, doLp);
        cCtrl.addView(actRow, aLp);
        contentContainer.addView(cCtrl);

        renderCleanTierCard("日常垃圾", 1);
        renderCleanTierCard("装扮与图片缓存", 2);
    }

    private void renderCleanTierCard(String title, int tier) {
        long tierTotal = 0L;
        boolean allChecked = true;
        for (CleanTarget t : cleanTargets) {
            if (t.tier != tier) continue;
            tierTotal += t.matchedBytes;
            if (!t.selected) allChecked = false;
        }

        LinearLayout card = makeCard();
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String titleText = cleanStatsLoaded
                ? title + " (" + StorageModels.formatBytes(tierTotal) + ")"
                : title;
        head.addView(makeTitle(titleText), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnAll = makeButton(allChecked ? "取消全选" : "全选", accentColor, subCardBgColor, strokeColor, v -> {
            boolean anyUnchecked = false;
            for (CleanTarget t : cleanTargets) {
                if (t.tier == tier && !t.selected) anyUnchecked = true;
            }
            for (CleanTarget t : cleanTargets) {
                if (t.tier == tier) t.selected = anyUnchecked;
            }
            renderCurrentTab();
        });
        btnAll.setTextSize(10.5f);
        btnAll.setPadding(dp(8f), dp(4f), dp(8f), dp(4f));
        head.addView(btnAll);
        card.addView(head);

        for (CleanTarget t : cleanTargets) {
            if (t.tier != tier) continue;
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(7f), 0, dp(7f));

            View box = makeCheckBoxVisual(t.selected, tier == 1 ? greenColor : orangeColor);
            row.addView(box);

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(10f), 0, dp(8f), 0);
            TextView tvT = new TextView(activity);
            tvT.setText(t.title);
            tvT.setTextSize(12.5f);
            tvT.getPaint().setFakeBoldText(true);
            tvT.setTextColor(textColor);
            info.addView(tvT);

            TextView tvD = new TextView(activity);
            tvD.setText(t.desc);
            tvD.setTextSize(10.5f);
            tvD.setTextColor(subTextColor);
            info.addView(tvD);
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout right = new LinearLayout(activity);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            TextView tvS = new TextView(activity);
            tvS.setText(cleanStatsLoaded ? StorageModels.formatBytes(t.matchedBytes) : "未计算");
            tvS.setTextSize(12f);
            tvS.getPaint().setFakeBoldText(true);
            tvS.setTextColor(t.matchedBytes > 0L ? (tier == 1 ? greenColor : orangeColor) : subTextColor);
            right.addView(tvS);
            if (cleanStatsLoaded) {
                TextView tvF = new TextView(activity);
                tvF.setText(t.matchedFiles + " 文件");
                tvF.setTextSize(10f);
                tvF.setTextColor(subTextColor);
                right.addView(tvF);
            }
            row.addView(right);

            row.setOnClickListener(v -> {
                t.selected = !t.selected;
                renderCurrentTab();
            });
            row.setOnLongClickListener(v -> {
                UiUtils.copyToClipboard(activity, "qq_clean_path", t.displayPath);
                ToastHelper.show(activity, t.displayPath);
                return true;
            });
            card.addView(row);
        }
        contentContainer.addView(card);
    }

    private void renderDirs(ScanResult res) {
        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.bottomMargin = dp(8f);
        String[] modes = new String[]{"目录浏览", "按自身", "按总计"};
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
        contentContainer.addView(modeRow, mLp);

        if (dirMode == DIR_MODE_HOT_SELF) {
            LinearLayout card = makeCard();
            card.addView(makeTitle("自身占用排行"));
            long base = Math.max(1L, res.totalLogicalBytes);
            for (DirNode n : res.topDirsBySelf) {
                long old90 = n.ageBytes[3] + n.ageBytes[4];
                String sub = StorageModels.formatBytes(n.selfBytes) + " | 直接" + n.directFileCount
                        + "文件 | >90天 " + StorageModels.formatPercent(old90, n.totalBytes);
                card.addView(makeDirRow(n, StorageModels.toShortDisplayPath(n.path, res.internalPath, res.externalPath, res.publicPath),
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
            card.addView(makeTitle("目录总占用排行"));
            long base = Math.max(1L, res.totalLogicalBytes);
            for (DirNode n : res.topDirsByTotal) {
                String sub = StorageModels.formatBytes(n.totalBytes) + " | " + n.fileCount + " 文件";
                card.addView(makeDirRow(n, StorageModels.toShortDisplayPath(n.path, res.internalPath, res.externalPath, res.publicPath),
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

        HorizontalScrollView rs = new HorizontalScrollView(activity);
        rs.setHorizontalScrollBarEnabled(false);
        LinearLayout rr = new LinearLayout(activity);
        rr.setOrientation(LinearLayout.HORIZONTAL);
        addRootChip(rr, "内部", res.internalRoot);
        addRootChip(rr, "外部", res.externalRoot);
        addRootChip(rr, "Tencent", res.publicRoot);
        rs.addView(rr);
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rsLp.bottomMargin = dp(8f);
        contentContainer.addView(rs, rsLp);

        if (browsingNode == null) browsingNode = res.externalRoot != null ? res.externalRoot : res.internalRoot;
        if (browsingNode == null) return;

        LinearLayout cur = makeCard();
        TextView tvCurPath = makeTitle(StorageModels.toShortDisplayPath(
                browsingNode.path, res.internalPath, res.externalPath, res.publicPath));
        tvCurPath.setOnLongClickListener(v -> {
            UiUtils.copyToClipboard(activity, "qq_dir_path", browsingNode.path);
            ToastHelper.show(activity, "已复制当前目录路径");
            return true;
        });
        cur.addView(tvCurPath);

        long old90 = browsingNode.ageBytes[3] + browsingNode.ageBytes[4];
        cur.addView(makeBody("[" + browsingNode.tagLabel + "] 总计 " + StorageModels.formatBytes(browsingNode.totalBytes)
                + " | 直接文件 " + StorageModels.formatBytes(browsingNode.selfBytes) + " (" + browsingNode.directFileCount + ")"
                + " | >90天 " + StorageModels.formatPercent(old90, browsingNode.totalBytes)));

        LinearLayout navBtns = new LinearLayout(activity);
        navBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(8f);

        boolean hasParent = browsingNode.parent != null;
        boolean hasGrandParent = hasParent && browsingNode.parent.parent != null;
        if (hasParent) {
            TextView up = makeButton("返回上级", accentColor, subCardBgColor, strokeColor, v -> {
                browsingNode = browsingNode.parent;
                renderCurrentTab();
                scrollTop();
            });
            up.setTextSize(11.5f);
            up.setPadding(dp(8f), dp(6f), dp(8f), dp(6f));
            navBtns.addView(up, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        if (hasGrandParent) {
            TextView rootBtn = makeButton("回根目录", subTextColor, subCardBgColor, strokeColor, v -> {
                DirNode curNode = browsingNode;
                while (curNode.parent != null) curNode = curNode.parent;
                browsingNode = curNode;
                renderCurrentTab();
                scrollTop();
            });
            rootBtn.setTextSize(11.5f);
            rootBtn.setPadding(dp(8f), dp(6f), dp(8f), dp(6f));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rLp.leftMargin = dp(6f);
            navBtns.addView(rootBtn, rLp);
        }
        String fileBtnLabel = browsingNode.directFileCount > 0
                ? "查看文件 (" + browsingNode.directFileCount + ")"
                : "查看文件";
        TextView preview = makeButton(fileBtnLabel, orangeColor, subCardBgColor, strokeColor,
                v -> showDirFilesDialog(browsingNode));
        preview.setTextSize(11.5f);
        preview.setPadding(dp(8f), dp(6f), dp(8f), dp(6f));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
        if (hasParent) pLp.leftMargin = dp(6f);
        navBtns.addView(preview, pLp);
        cur.addView(navBtns, nLp);
        contentContainer.addView(cur);

        LinearLayout listCard = makeCard();
        listCard.addView(makeTitle("子目录，长按复制路径"));
        if (browsingNode.children == null || browsingNode.children.isEmpty()) {
            listCard.addView(makeBody("下面没有子目录了，可点击上方“查看文件”浏览目录内文件。"));
        } else {
            List<DirNode> kids = new ArrayList<>(browsingNode.children.values());
            kids.sort((a, b) -> Long.compare(b.totalBytes, a.totalBytes));
            int limit = Math.min(100, kids.size());
            long base = Math.max(1L, browsingNode.totalBytes);
            for (int i = 0; i < limit; i++) {
                DirNode child = kids.get(i);
                long cOld90 = child.ageBytes[3] + child.ageBytes[4];
                String sub = StorageModels.formatBytes(child.totalBytes) + " ("
                        + StorageModels.formatPercent(child.totalBytes, browsingNode.totalBytes) + ") | "
                        + child.fileCount + "文件 | >90天 " + StorageModels.formatPercent(cOld90, child.totalBytes);
                listCard.addView(makeDirRow(child, child.name, sub, child.totalBytes, base, () -> {
                    browsingNode = child;
                    renderCurrentTab();
                    scrollTop();
                }));
            }
        }
        contentContainer.addView(listCard);
    }

    private void showDirFilesDialog(DirNode dir) {
        if (dir == null || lastResult == null) return;
        runWorker("zzz-storage-list-files", () -> {
            List<FileEntry> files = StorageScanner.listDirectFiles(dir, 40);
            mainHandler.post(() -> {
                if (!isUiAlive()) return;
                if (files.isEmpty()) {
                    ToastHelper.show(activity, "当前目录没有直接文件");
                    return;
                }
                LinearLayout list = new LinearLayout(activity);
                list.setOrientation(LinearLayout.VERTICAL);
                for (FileEntry fe : files) {
                    TextView tv = new TextView(activity);
                    String name = new File(fe.path).getName();
                    tv.setText(name + "\n" + StorageModels.formatBytes(fe.size) + " | " + StorageModels.formatDate(fe.mtimeMs));
                    tv.setTextSize(11.5f);
                    tv.setTextColor(textColor);
                    tv.setPadding(dp(8f), dp(6f), dp(8f), dp(6f));
                    applyBox(tv, subCardBgColor, strokeColor, 7f);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = dp(5f);
                    tv.setOnClickListener(v -> showFileHeadPreview(fe.path));
                    tv.setOnLongClickListener(v -> {
                        UiUtils.copyToClipboard(activity, "qq_file_path", fe.path);
                        ToastHelper.show(activity, "已复制文件路径");
                        return true;
                    });
                    list.addView(tv, lp);
                }
                ScrollView sv = new ScrollView(activity);
                sv.addView(list);
                LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(360f));
                sv.setLayoutParams(svLp);
                SettingDialogBuilder.build(activity, "当前目录前 " + files.size() + " 个文件")
                        .setSubTitle("点击查看文件开头 256 字节，长按复制路径")
                        .addCustomView(sv)
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
    }

    private void showFileHeadPreview(String path) {
        if (lastResult == null) return;
        final ScanResult res = lastResult;
        runWorker("zzz-storage-preview", () -> {
            String preview = StorageScanner.readFileHeadPreview(
                    path, res.internalPath, res.externalPath, res.publicPath, 256);
            mainHandler.post(() -> {
                if (!isUiAlive()) return;
                TextView tv = new TextView(activity);
                tv.setText(preview);
                tv.setTextSize(10.5f);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setTextColor(textColor);
                tv.setTextIsSelectable(true);
                tv.setPadding(dp(8f), dp(8f), dp(8f), dp(8f));
                applyBox(tv, subCardBgColor, strokeColor, 8f);
                SettingDialogBuilder.build(activity, "文件头预览")
                        .addCustomView(tv)
                        .setNegativeButton("复制", d -> {
                            UiUtils.copyToClipboard(activity, "qq_file_preview", preview);
                            ToastHelper.show(activity, "已复制预览内容");
                        })
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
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
        summary.addView(makeTitle("重复文件"));
        if (!res.options.detectDuplicates) {
            summary.addView(makeBody("本次扫描未勾选“检测重复文件”。"));
            contentContainer.addView(summary);
            return;
        }
        summary.addView(makeKv("阈值 / 扫描 / 跳过", StorageModels.formatBytes(res.options.minDupBytes)
                + " / " + res.dupCandidatesCount + " / " + res.dupSkippedCoreCount));
        summary.addView(makeKv("组数 / 多余 / 可省", res.dupGroupCount + " / " + res.dupExtraFiles
                + " / " + StorageModels.formatBytes(res.dupWastedBytes)));
        contentContainer.addView(summary);

        if (!res.dupPatterns.isEmpty()) {
            LinearLayout patCard = makeCard();
            patCard.addView(makeTitle("最多重复"));
            long base = Math.max(1L, res.dupWastedBytes);
            for (int i = 0; i < Math.min(25, res.dupPatterns.size()); i++) {
                DupPatternStat ps = res.dupPatterns.get(i);
                patCard.addView(makeBarRow((i + 1) + ". " + ps.pattern,
                        StorageModels.formatBytes(ps.wastedBytes) + " | " + ps.groupCount + "组/" + ps.extraFileCount + "份",
                        ps.wastedBytes, base, orangeColor));
            }
            contentContainer.addView(patCard);
        }

        LinearLayout grpCard = makeCard();
        grpCard.addView(makeTitle("重复最多的文件，展开后点击预览或长按复制"));
        for (int i = 0; i < Math.min(60, res.dupGroups.size()); i++) {
            DupGroup g = res.dupGroups.get(i);
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(10f), dp(8f), dp(10f), dp(8f));
            applyBox(box, subCardBgColor, strokeColor, 8f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6f);

            boolean expanded = expandedDupHashes.contains(g.hashHex);
            TextView tvHead = new TextView(activity);
            tvHead.setText((i + 1) + ". " + StorageModels.formatBytes(g.fileSize) + " x " + g.files.size()
                    + " | 多出 " + StorageModels.formatBytes(g.getWastedBytes()) + (expanded ? " [收起]" : " [展开]"));
            tvHead.setTextSize(12f);
            tvHead.getPaint().setFakeBoldText(true);
            tvHead.setTextColor(textColor);
            box.addView(tvHead);

            TextView tvPat = new TextView(activity);
            tvPat.setText(g.dirPattern);
            tvPat.setTextSize(10.5f);
            tvPat.setTextColor(subTextColor);
            box.addView(tvPat);

            box.setOnClickListener(v -> {
                if (!expandedDupHashes.add(g.hashHex)) expandedDupHashes.remove(g.hashHex);
                renderCurrentTab();
            });
            if (expanded) {
                for (int j = 0; j < Math.min(20, g.files.size()); j++) {
                    FileEntry fe = g.files.get(j);
                    TextView tvF = new TextView(activity);
                    tvF.setText("- [" + fe.tagLabel + "] "
                            + StorageModels.toShortDisplayPath(fe.path, res.internalPath, res.externalPath, res.publicPath)
                            + " (" + StorageModels.formatDate(fe.mtimeMs) + ")");
                    tvF.setTextSize(10.5f);
                    tvF.setTextColor(textColor);
                    tvF.setPadding(0, dp(3f), 0, dp(3f));
                    tvF.setOnClickListener(v -> showFileHeadPreview(fe.path));
                    tvF.setOnLongClickListener(v -> {
                        UiUtils.copyToClipboard(activity, "qq_dup_path", fe.path);
                        ToastHelper.show(activity, "已复制文件路径");
                        return true;
                    });
                    box.addView(tvF);
                }
            }
            grpCard.addView(box, lp);
        }
        contentContainer.addView(grpCard);
    }

    private void renderLargeFiles(ScanResult res) {
        LinearLayout card = makeCard();
        card.addView(makeTitle("单文件占用 Top " + res.topFiles.size()));
        card.addView(makeBody("点击文件可预览开头 256 字节，长按复制完整路径"));
        if (!res.topFiles.isEmpty()) {
            long base = Math.max(1L, res.topFiles.get(0).size);
            for (int i = 0; i < res.topFiles.size(); i++) {
                FileEntry fe = res.topFiles.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, dp(6f), 0, dp(6f));
                TextView tvN = new TextView(activity);
                tvN.setText((i + 1) + ". " + StorageModels.toShortDisplayPath(fe.path, res.internalPath, res.externalPath, res.publicPath));
                tvN.setTextSize(12f);
                tvN.setTextColor(textColor);
                row.addView(tvN);
                TextView tvM = new TextView(activity);
                tvM.setText(StorageModels.formatBytes(fe.size) + " | [" + fe.tagLabel + "] | " + StorageModels.formatDate(fe.mtimeMs));
                tvM.setTextSize(10.5f);
                tvM.setTextColor(subTextColor);
                row.addView(tvM);
                row.addView(makeMiniBar(fe.size, base, accentColor));
                row.setOnClickListener(v -> showFileHeadPreview(fe.path));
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
        cMeta.addView(makeTitle("QQ 官方规则"));
        cMeta.addView(makeKv("clean_up_thorough 开关",
                ws.switchReadOk ? (ws.cleanUpThoroughSwitch ? "开启" : "关闭") : "读取失败"));
        cMeta.addView(makeKv("云端配置 / 本地工具", (ws.cloudConfigReadOk ? "成功" : "失败")
                + " / " + ws.localToolLoadedCount + "/" + ws.localToolClassCount));
        contentContainer.addView(cMeta);

        LinearLayout cList = makeCard();
        cList.addView(makeTitle("官方保护的目录，长按复制"));
        List<WhitelistEntry> sorted = new ArrayList<>(ws.entries);
        sorted.sort((a, b) -> Long.compare(b.matchedSize, a.matchedSize));
        int limit = Math.min(120, sorted.size());
        for (int i = 0; i < limit; i++) {
            WhitelistEntry e = sorted.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(5f), 0, dp(5f));
            TextView tvT = new TextView(activity);
            String sz = e.matchedSize >= 0L ? StorageModels.formatBytes(e.matchedSize) : e.matchedState;
            tvT.setText("[" + e.source + (e.isDeleteWhiteList ? "|DEL_WL" : "") + "]  " + sz);
            tvT.setTextSize(11.5f);
            tvT.getPaint().setFakeBoldText(true);
            tvT.setTextColor(colorForTag(e.tagType));
            row.addView(tvT);
            TextView tvP = new TextView(activity);
            tvP.setText(StorageModels.toShortDisplayPath(e.rawPath, res.internalPath, res.externalPath, res.publicPath));
            tvP.setTextSize(11f);
            tvP.setTextColor(textColor);
            row.addView(tvP);
            row.setOnLongClickListener(v -> {
                UiUtils.copyToClipboard(activity, "qq_wl_path", e.rawPath);
                ToastHelper.show(activity, "已复制白名单路径");
                return true;
            });
            cList.addView(row);
        }
        contentContainer.addView(cList);
    }

    private interface BoolListener {
        void onChanged(boolean checked);
    }

    private TextView makeCheckBoxVisual(boolean checked, int color) {
        TextView box = new TextView(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(18f), dp(18f));
        box.setLayoutParams(lp);
        box.setGravity(Gravity.CENTER);
        box.setTextSize(11f);
        box.getPaint().setFakeBoldText(true);
        styleCheckBoxVisual(box, checked, color);
        return box;
    }

    private void styleCheckBoxVisual(TextView box, boolean checked, int color) {
        box.setText(checked ? "✓" : "");
        box.setTextColor(Color.WHITE);
        applyBox(box, checked ? color : Color.TRANSPARENT, checked ? color : subTextColor, 4.5f);
    }

    private View makeDirRow(DirNode node, String title, String subText, long val, long base, Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(7f), 0, dp(7f));
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvN = new TextView(activity);
        tvN.setText(title);
        tvN.setTextSize(12.5f);
        tvN.getPaint().setFakeBoldText(true);
        tvN.setTextColor(textColor);
        top.addView(tvN, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int bCol = colorForTag(node.tagType);
        TextView tvB = new TextView(activity);
        tvB.setText(shortBadgeText(node));
        tvB.setTextSize(10f);
        tvB.setTextColor(bCol);
        tvB.setPadding(dp(6f), dp(2f), dp(6f), dp(2f));
        applyBox(tvB, Color.TRANSPARENT, bCol, 6f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(6f);
        top.addView(tvB, bLp);
        row.addView(top);

        TextView tvS = new TextView(activity);
        tvS.setText(subText);
        tvS.setTextSize(11f);
        tvS.setTextColor(subTextColor);
        tvS.setPadding(0, dp(2f), 0, dp(3f));
        row.addView(tvS);
        row.addView(makeMiniBar(val, base, bCol));

        row.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        row.setOnLongClickListener(v -> {
            UiUtils.copyToClipboard(activity, "qq_dir_path", node.path);
            ToastHelper.show(activity, "已复制 " + node.name);
            return true;
        });
        return row;
    }

    private String shortBadgeText(DirNode node) {
        if (node.tagType == StorageModels.TAG_USER_PROTECT) return "保护";
        if (node.tagType == StorageModels.TAG_CORE) return "禁删";
        if (node.tagType == StorageModels.TAG_SYS_CACHE) return "缓存";
        if (node.tagType == StorageModels.TAG_PUBLIC) return "公共";
        if (node.tagType == StorageModels.TAG_UNPROTECTED) return "未保护";
        if (node.tagLabel != null && node.tagLabel.startsWith("TOOL:")) return node.tagLabel.substring(5);
        return "云端";
    }

    private int colorForTag(int tagType) {
        switch (tagType) {
            case StorageModels.TAG_USER_PROTECT: return accentColor;
            case StorageModels.TAG_CORE: return dangerColor;
            case StorageModels.TAG_SYS_CACHE: return greenColor;
            case StorageModels.TAG_WL_LOCAL:
            case StorageModels.TAG_WL_CLOUD: return orangeColor;
            case StorageModels.TAG_PUBLIC: return accentColor;
            default: return subTextColor;
        }
    }

    private void setBusy(boolean isBusy, String phaseText) {
        busy = isBusy;
        if (isBusy) {
            btnScan.setText("取消");
            btnScan.setEnabled(true);
            applyBox(btnScan, dangerColor, dangerColor, 9f);
            setSecondaryEnabled(false);
            progressPanel.setVisibility(View.VISIBLE);
            tvProgressPhase.setText(phaseText);
            tvProgressStats.setText("");
            tvProgressPath.setText("");
        } else {
            progressPanel.setVisibility(View.GONE);
            btnScan.setEnabled(true);
            btnScan.setText(lastResult != null ? "重新扫描" : "开始扫描");
            applyBox(btnScan, accentColor, accentColor, 9f);
            setSecondaryEnabled(lastResult != null);
        }
    }

    private void setSecondaryEnabled(boolean enabled) {
        btnExport.setEnabled(enabled);
        btnCopy.setEnabled(enabled);
        btnExport.setTextColor(enabled ? accentColor : subTextColor);
        btnCopy.setTextColor(enabled ? accentColor : subTextColor);
        btnExport.setAlpha(enabled ? 1.0f : 0.48f);
        btnCopy.setAlpha(enabled ? 1.0f : 0.48f);
    }

    private void postProgress(int gen, String phase, String stats, String path) {
        mainHandler.post(() -> {
            if (!isUiAlive() || gen != taskGen.get()) return;
            tvProgressPhase.setText(phase);
            tvProgressStats.setText(stats);
            if (path != null && !path.isEmpty()) tvProgressPath.setText(path);
        });
    }

    private void runWorker(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12f), dp(10f), dp(12f), dp(10f));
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
        tv.setTextSize(13f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(textColor);
        tv.setPadding(0, 0, 0, dp(5f));
        return tv;
    }

    private TextView makeBody(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setTextColor(subTextColor);
        tv.setLineSpacing(dp(2f), 1f);
        return tv;
    }

    private View makeKv(String k, String v) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2f), 0, dp(2f));
        TextView tvK = new TextView(activity);
        tvK.setText(k);
        tvK.setTextSize(11.5f);
        tvK.setTextColor(subTextColor);
        row.addView(tvK, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvV = new TextView(activity);
        tvV.setText(v);
        tvV.setTextSize(11.5f);
        tvV.setTextColor(textColor);
        row.addView(tvV);
        return row;
    }

    private View makeBarRow(String label, String right, long val, long total, int col) {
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
        tvR.setText(right);
        tvR.setTextSize(11f);
        tvR.setTextColor(subTextColor);
        tvR.setPadding(dp(8f), 0, 0, 0);
        top.addView(tvR);
        box.addView(top);
        box.addView(makeMiniBar(val, total, col));
        return box;
    }

    private View makeMiniBar(long val, long total, int col) {
        LinearLayout track = new LinearLayout(activity);
        track.setOrientation(LinearLayout.HORIZONTAL);
        applyBox(track, subCardBgColor, Color.TRANSPARENT, 3f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4.5f));
        lp.topMargin = dp(2.5f);
        track.setLayoutParams(lp);
        float ratio = total > 0L ? Math.max(0f, Math.min(1f, (float) val / (float) total)) : 0f;
        if (ratio > 0f && ratio < 0.01f) ratio = 0.01f;
        View fill = new View(activity);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(col);
        gd.setCornerRadius(dp(3f));
        fill.setBackground(gd);
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, ratio));
        track.addView(new View(activity), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - ratio)));
        return track;
    }

    private TextView makeButton(String text, int txtColor, int fillColor, int borderColor, View.OnClickListener click) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(txtColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        applyBox(tv, fillColor, borderColor, 9f);
        tv.setOnClickListener(click);
        return tv;
    }

    private void applyBox(View v, int fill, int border, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (border != Color.TRANSPARENT) gd.setStroke(dp(1f), border);
        v.setBackground(gd);
    }

    private boolean isUiAlive() {
        return dialog != null && dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void scrollTop() {
        if (contentScroll != null) contentScroll.post(() -> contentScroll.scrollTo(0, 0));
    }

    private int dp(float v) {
        return UiUtils.dp2px(activity, v);
    }
}