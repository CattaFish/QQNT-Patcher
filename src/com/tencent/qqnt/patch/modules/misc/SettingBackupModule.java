package com.tencent.qqnt.patch.modules.misc;

import android.app.Activity;
import android.app.Dialog;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.ModuleManager;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.config.FeatureConfig;
import com.tencent.qqnt.patch.plugin.PluginManager;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zzz 设置导入与导出管理模块
 */
public class SettingBackupModule implements IPatchModule {

    private static final String TAG = "SettingBackup";
    public static final String FEATURE_ID = "setting_backup";

    private static final String BACKUP_FORMAT = "qqnt_patcher_settings";
    private static final int BACKUP_VERSION = 1;
    private static final String BACKUP_SUBDIR = "backups";
    private static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;

    private static final String PICKER_FRAG_TAG = "zzz_setting_backup_picker_frag";
    private static final String ARG_MODE = "backup_picker_mode";
    private static final String ARG_FILE_NAME = "backup_picker_file_name";
    private static final int MODE_EXPORT_DOC = 1;
    private static final int MODE_IMPORT_DOC = 2;
    private static final int REQ_EXPORT_DOC = 10931;
    private static final int REQ_IMPORT_DOC = 10932;

    private static volatile String sPendingExportJson = null;
    private static volatile String sPendingExportName = null;
    private static volatile WeakReference<Runnable> sPendingRefreshRef = null;

    private static final Map<String, String> sSummaryCache = new ConcurrentHashMap<>();
    private static final ExecutorService sMetaWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzSettingBackup-Meta");
        t.setDaemon(true);
        return t;
    });

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "Zzz 设置备份";
    }

    @Override
    public String getCategory() {
        return CATEGORY_MISC;
    }

    @Override
    public String getSubName() {
        return "导入导出 Zzz 模块开关与配置";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public boolean showInSettings() {
        return false;
    }

    @Override
    public boolean hasConfig() {
        return false;
    }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        return Collections.emptyList();
    }

    public static Object createSettingView(ClassLoader cl, Activity activity, Runnable onRefresh) {
        Context ctx = activity != null ? activity.getApplicationContext() : AppContext.get();
        int count = ctx != null ? listBackupFiles(getBackupDir(ctx, false)).size() : 0;
        String rightText = count > 0 ? (count + " 个备份") : "导入 / 导出";
        return NativeSettingHelper.createClickable(
                cl, "Zzz 设置备份", rightText, true, false,
                v -> showMainDialog(activity, onRefresh)
        );
    }

    private static final class BackupPackage {
        final int version;
        final String appVersion;
        final String exportedAt;
        final String sourceName;
        final Map<String, Object> entries;
        final int enabledModules;
        final int enabledPlugins;

        BackupPackage(int version, String appVersion, String exportedAt, String sourceName,
                      Map<String, Object> entries, int enabledModules, int enabledPlugins) {
            this.version = version;
            this.appVersion = appVersion;
            this.exportedAt = exportedAt;
            this.sourceName = sourceName;
            this.entries = entries;
            this.enabledModules = enabledModules;
            this.enabledPlugins = enabledPlugins;
        }
    }

    private static String buildSummaryCacheKey(File f) {
        return f.getAbsolutePath() + "@" + f.lastModified() + "@" + f.length();
    }

    private static String getCachedSummary(File f) {
        return sSummaryCache.get(buildSummaryCacheKey(f));
    }

    private static String loadAndCacheSummary(File f) {
        String key = buildSummaryCacheKey(f);
        String cached = sSummaryCache.get(key);
        if (cached != null) {
            return cached;
        }
        String summary = inspectBackupSummary(f);
        if (sSummaryCache.size() > 100) {
            sSummaryCache.clear();
        }
        sSummaryCache.put(key, summary);
        return summary;
    }

    public static void showMainDialog(Activity activity, Runnable onRefresh) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        Context context = activity.getApplicationContext();
        File backupDir = getBackupDir(context, true);
        String dirPath = backupDir.getAbsolutePath();
        List<File> backupFiles = listBackupFiles(backupDir);

        Map<String, Object> liveEntries = ConfigManager.exportAllEntries();
        int liveModuleCount = countLiveEnabledModules();

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "Zzz 设置备份");
        dlg.setSubTitle("当前 " + liveEntries.size() + " 项配置，" + liveModuleCount + " 个模块已开启");

        dlg.addTip("目录: " + dirPath + " (点击复制)", v -> {
            if (UiUtils.copyToClipboard(activity, "zzz_backup_dir", dirPath)) {
                ToastHelper.show(activity, "已复制目录路径");
            } else {
                ToastHelper.show(activity, "复制路径失败");
            }
        });

        final Dialog[] mainDialogRef = new Dialog[1];
        final int[] selectedIdx = new int[]{0};
        final boolean[] loadingRestore = new boolean[]{false};
        final List<TextView> descViews = new ArrayList<>();
        final List<String> suffixes = new ArrayList<>();
        final List<Integer> pendingIndices = new ArrayList<>();

        if (backupFiles.isEmpty()) {
            dlg.addTip("暂无本地备份", null);
        } else {
            List<SettingDialogBuilder.OptionCard> cards = new ArrayList<>();
            SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
            for (int i = 0; i < backupFiles.size(); i++) {
                File f = backupFiles.get(i);
                String suffix = formatFileSize(f.length()) + "  " + sdf.format(new Date(f.lastModified()));
                suffixes.add(suffix);
                String cached = getCachedSummary(f);
                String summary = (cached != null) ? cached : "读取中...";
                if (cached == null) {
                    pendingIndices.add(i);
                }
                String desc = (summary.isEmpty() ? "" : summary + "  ") + suffix;
                cards.add(new SettingDialogBuilder.OptionCard(f.getName(), desc));
            }
            dlg.addRadioCards(cards, 0, index -> selectedIdx[0] = index, descViews);
        }

        // 固定在滚动列表下方、主按钮行上方
        dlg.addFooterView(buildActionRow(
                activity,
                dlg,
                v -> {
                    if (mainDialogRef[0] != null) mainDialogRef[0].dismiss();
                    showExportDialog(activity, onRefresh);
                },
                v -> {
                    if (mainDialogRef[0] != null) mainDialogRef[0].dismiss();
                    launchImportPicker(activity, onRefresh);
                }
        ));

        dlg.addFooterView(buildClipboardButton(
                activity,
                dlg,
                v -> handleClipboardImport(activity, mainDialogRef[0], onRefresh)
        ));

        if (backupFiles.isEmpty()) {
            dlg.setPositiveButton(null, null);
            dlg.setNegativeButton("关闭", null);
        } else {
            dlg.setNeutralButton("删除", d -> {
                int idx = selectedIdx[0];
                if (idx >= 0 && idx < backupFiles.size()) {
                    File target = backupFiles.get(idx);
                    d.dismiss();
                    showDeleteConfirmDialog(activity, target, onRefresh);
                }
            });
            dlg.setNegativeButton("关闭", null);
            dlg.setPositiveButton("恢复", d -> {
                if (loadingRestore[0]) return;
                int idx = selectedIdx[0];
                if (idx < 0 || idx >= backupFiles.size()) return;
                final File target = backupFiles.get(idx);
                loadingRestore[0] = true;
                sMetaWorker.execute(() -> {
                    String raw = readTextFromFile(target);
                    BackupPackage pkg = parseBackupJson(raw, target.getName());
                    AppContext.runOnUIThread(() -> {
                        loadingRestore[0] = false;
                        if (activity.isFinishing() || activity.isDestroyed() || !d.isShowing()) {
                            return;
                        }
                        if (pkg == null) {
                            ToastHelper.show(activity, "备份文件格式无效或已损坏");
                            return;
                        }
                        d.dismiss();
                        showImportConfirmDialog(activity, pkg, true, onRefresh);
                    });
                });
            });
        }

        final Dialog dialog = dlg.show();
        mainDialogRef[0] = dialog;

        if (dialog != null && !pendingIndices.isEmpty()) {
            sMetaWorker.execute(() -> {
                for (int idx : pendingIndices) {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                        return;
                    }
                    final File f = backupFiles.get(idx);
                    final String summary = loadAndCacheSummary(f);
                    final String finalDesc = (summary.isEmpty() ? "" : summary + "  ") + suffixes.get(idx);
                    final TextView tv = (idx < descViews.size()) ? descViews.get(idx) : null;
                    if (tv == null) continue;
                    AppContext.runOnUIThread(() -> {
                        if (dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed()) {
                            tv.setText(finalDesc);
                            tv.setVisibility(View.VISIBLE);
                        }
                    });
                }
            });
        }
    }

    private static View buildActionRow(
            Activity activity,
            SettingDialogBuilder dlg,
            View.OnClickListener onExport,
            View.OnClickListener onImportFile
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = 0;
        rowLp.bottomMargin = SettingDialogBuilder.dp2px(activity, 8);
        row.setLayoutParams(rowLp);

        TextView btnExport = createCardButton(activity, dlg, "导出设置", dlg.accentColor, onExport);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = SettingDialogBuilder.dp2px(activity, 6);
        row.addView(btnExport, leftLp);

        TextView btnImport = createCardButton(activity, dlg, "导入文件", dlg.greenColor, onImportFile);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rightLp.leftMargin = SettingDialogBuilder.dp2px(activity, 6);
        row.addView(btnImport, rightLp);

        return row;
    }

    private static View buildClipboardButton(
            Activity activity,
            SettingDialogBuilder dlg,
            View.OnClickListener onClick
    ) {
        TextView btn = createCardButton(activity, dlg, "从剪贴板导入 JSON", dlg.textColor, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = 0;
        btn.setLayoutParams(lp);
        return btn;
    }

    private static TextView createCardButton(
            Activity activity,
            SettingDialogBuilder dlg,
            String text,
            int textColor,
            View.OnClickListener listener
    ) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        int padV = SettingDialogBuilder.dp2px(activity, 11);
        int padH = SettingDialogBuilder.dp2px(activity, 8);
        tv.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dlg.cardBgColor);
        bg.setCornerRadius(SettingDialogBuilder.dp2px(activity, 10));
        bg.setStroke(SettingDialogBuilder.dp2px(activity, 1), dlg.strokeColor);
        tv.setBackground(bg);

        tv.setOnClickListener(listener);
        return tv;
    }

    private static void showExportDialog(Activity activity, Runnable onRefresh) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        Context context = activity.getApplicationContext();
        File backupDir = getBackupDir(context, true);
        String timeSuffix = new SimpleDateFormat("MMdd_HHmm", Locale.getDefault()).format(new Date());
        String defaultName = "zzz_settings_" + timeSuffix;

        Map<String, Object> liveEntries = ConfigManager.exportAllEntries();
        int liveModuleCount = countLiveEnabledModules();

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "导出 Zzz 设置");
        dlg.setSubTitle("当前 " + liveEntries.size() + " 项配置，" + liveModuleCount + " 个模块已开启");
        dlg.addInput("备份文件名", defaultName, true, false, null);

        final int[] targetMode = new int[]{0};
        dlg.addRadioCards(Arrays.asList(
                new SettingDialogBuilder.OptionCard("保存到本地目录", backupDir.getAbsolutePath()),
                new SettingDialogBuilder.OptionCard("导出到系统目录", "通过系统文件管理器另存为 .json"),
                new SettingDialogBuilder.OptionCard("复制到剪贴板", "将配置 JSON 文本复制到剪贴板")
        ), 0, idx -> targetMode[0] = idx);

        dlg.setNegativeButton("返回", d -> {
            d.dismiss();
            showMainDialog(activity, onRefresh);
        });

        dlg.setPositiveButton("导出", d -> {
            String fileName = sanitizeJsonFileName(dlg.getInputValue(0), defaultName);
            int mode = targetMode[0];
            d.dismiss();

            if (mode == 2) {
                String json = buildBackupJson();
                if (json == null) {
                    ToastHelper.show(activity, "生成配置备份失败");
                    return;
                }
                if (UiUtils.copyToClipboard(context, "zzz_settings_backup", json)) {
                    ToastHelper.show(activity, "已复制设置 JSON 到剪贴板");
                } else {
                    ToastHelper.show(activity, "复制剪贴板失败");
                }
                return;
            }

            if (mode == 1) {
                String json = buildBackupJson();
                if (json == null) {
                    ToastHelper.show(activity, "生成配置备份失败");
                    return;
                }
                launchExportPicker(activity, fileName, json, onRefresh);
                return;
            }

            File outFile = new File(backupDir, fileName);
            new Thread(() -> {
                String json = buildBackupJson();
                String err = (json == null) ? "生成配置备份失败" : writeBackupToFile(outFile, json);
                AppContext.runOnUIThread(() -> {
                    if (err == null) {
                        ToastHelper.show(context, "已保存备份: " + outFile.getName());
                        if (onRefresh != null) onRefresh.run();
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            showMainDialog(activity, onRefresh);
                        }
                    } else {
                        ToastHelper.show(context, "保存失败: " + err);
                    }
                });
            }).start();
        });

        dlg.show();
    }

    private static void showDeleteConfirmDialog(Activity activity, File targetFile, Runnable onRefresh) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "删除备份");
        dlg.setSubTitle("确定删除 " + targetFile.getName() + "？");

        dlg.setPositiveButton("删除", d -> {
            String cacheKey = buildSummaryCacheKey(targetFile);
            boolean ok = targetFile.delete();
            if (ok) {
                sSummaryCache.remove(cacheKey);
            }
            ToastHelper.show(activity, ok ? "已删除" : "删除失败");
            d.dismiss();
            if (onRefresh != null) onRefresh.run();
            showMainDialog(activity, onRefresh);
        });

        dlg.setNegativeButton("取消", d -> {
            d.dismiss();
            showMainDialog(activity, onRefresh);
        });

        dlg.show();
    }

    private static void handleClipboardImport(Activity activity, Dialog hostDialog, Runnable onRefresh) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        String clipText = readClipboardText(activity);
        if (clipText == null || clipText.trim().isEmpty()) {
            ToastHelper.show(activity, "剪贴板为空");
            return;
        }

        BackupPackage pkg = parseBackupJson(clipText, "剪贴板");
        if (pkg == null) {
            ToastHelper.show(activity, "剪贴板里不是有效的设置备份");
            return;
        }

        if (hostDialog != null && hostDialog.isShowing()) {
            hostDialog.dismiss();
        }
        showImportConfirmDialog(activity, pkg, true, onRefresh);
    }

    private static void showImportConfirmDialog(
            Activity activity,
            BackupPackage pkg,
            boolean reopenMainOnCancel,
            Runnable onRefresh
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        final Context appCtx = activity.getApplicationContext();
        final boolean[] replaceExisting = new boolean[]{true};

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "确认导入设置");
        dlg.setSubTitle("来源: " + pkg.sourceName);

        StringBuilder info = new StringBuilder();
        info.append("共 ").append(pkg.entries.size())
                .append(" 项配置，开启 ").append(pkg.enabledModules)
                .append(" 个模块、").append(pkg.enabledPlugins).append(" 个脚本");
        if (!pkg.exportedAt.isEmpty()) {
            info.append("\n导出时间: ").append(pkg.exportedAt);
        }
        if (!pkg.appVersion.isEmpty()) {
            info.append("  (").append(pkg.appVersion).append(")");
        }
        dlg.addTip(info.toString(), null);

        dlg.addSwitch(
                "覆盖现有设置",
                "开启：清空当前设置后再还原\n关闭：只合并备份里的设置",
                true,
                checked -> replaceExisting[0] = checked
        );

        dlg.setNegativeButton("取消", d -> {
            d.dismiss();
            if (reopenMainOnCancel && !activity.isFinishing() && !activity.isDestroyed()) {
                showMainDialog(activity, onRefresh);
            }
        });

        dlg.setPositiveButton("导入", d -> {
            final boolean overwrite = replaceExisting[0];
            d.dismiss();
            new Thread(() -> {
                String err = performImport(appCtx, pkg, overwrite);
                AppContext.runOnUIThread(() -> {
                    if (err == null) {
                        ToastHelper.show(appCtx, "已导入 " + pkg.entries.size() + " 项设置，部分功能重启 QQ 后生效");
                        if (onRefresh != null) onRefresh.run();
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            showMainDialog(activity, onRefresh);
                        }
                    } else {
                        ToastHelper.show(appCtx, "导入失败: " + err);
                    }
                });
            }).start();
        });

        dlg.show();
    }

    private static String performImport(Context context, BackupPackage pkg, boolean overwrite) {
        if (pkg == null || pkg.entries == null) {
            return "备份内容为空";
        }
        boolean ok = ConfigManager.importAllEntries(pkg.entries, overwrite);
        if (!ok) {
            return "写入配置失败";
        }

        ModuleManager.dispatchConfigReload();

        try {
            if (FeatureConfig.has("script")) {
                PluginManager.reloadAll(context);
            }
        } catch (Throwable ignored) {}

        PLog.i(TAG, "设置导入完成: source=" + pkg.sourceName
                + ", items=" + pkg.entries.size() + ", overwrite=" + overwrite);
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void launchExportPicker(Activity activity, String fileName, String jsonPayload, Runnable onRefresh) {
        sPendingExportName = fileName;
        sPendingExportJson = jsonPayload;
        sPendingRefreshRef = (onRefresh != null) ? new WeakReference<>(onRefresh) : null;
        attachPickerFragment(activity, MODE_EXPORT_DOC, fileName);
    }

    @SuppressWarnings("deprecation")
    private static void launchImportPicker(Activity activity, Runnable onRefresh) {
        sPendingRefreshRef = (onRefresh != null) ? new WeakReference<>(onRefresh) : null;
        attachPickerFragment(activity, MODE_IMPORT_DOC, null);
    }

    @SuppressWarnings("deprecation")
    private static void attachPickerFragment(Activity activity, int mode, String fileName) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            clearPendingPickerState();
            return;
        }
        try {
            FragmentManager fm = activity.getFragmentManager();
            Fragment existing = fm.findFragmentByTag(PICKER_FRAG_TAG);
            if (existing != null) {
                fm.beginTransaction().remove(existing).commitAllowingStateLoss();
            }
            BackupPickerFragment frag = new BackupPickerFragment();
            Bundle args = new Bundle();
            args.putInt(ARG_MODE, mode);
            if (fileName != null) {
                args.putString(ARG_FILE_NAME, fileName);
            }
            frag.setArguments(args);
            fm.beginTransaction().add(frag, PICKER_FRAG_TAG).commitAllowingStateLoss();
            fm.executePendingTransactions();
            frag.launchPicker();
        } catch (Throwable t) {
            clearPendingPickerState();
            PLog.e(TAG, "拉起系统文件选择器失败", t);
            ToastHelper.show(activity, "打开文件选择器失败: " + t.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    public static class BackupPickerFragment extends Fragment {
        public BackupPickerFragment() {}

        public void launchPicker() {
            Activity act = getActivity();
            if (!isAdded() || act == null) return;

            Bundle args = getArguments();
            int mode = args != null ? args.getInt(ARG_MODE, MODE_IMPORT_DOC) : MODE_IMPORT_DOC;
            String fileName = args != null ? args.getString(ARG_FILE_NAME, "zzz_settings.json") : "zzz_settings.json";

            try {
                if (mode == MODE_EXPORT_DOC) {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/json");
                    intent.putExtra(Intent.EXTRA_TITLE, fileName);
                    startActivityForResult(intent, REQ_EXPORT_DOC);
                } else {
                    // 使用 */* 避免部分系统文件选择器因无法识别 .json MIME 将备份文件置灰
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    try {
                        startActivityForResult(intent, REQ_IMPORT_DOC);
                    } catch (ActivityNotFoundException ignored) {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("*/*");
                        startActivityForResult(Intent.createChooser(fallback, "选择 Zzz 设置备份"), REQ_IMPORT_DOC);
                    }
                }
            } catch (Throwable t) {
                PLog.e(TAG, "启动文件选择器异常", t);
                ToastHelper.show(act, "无法打开系统文件管理器，请改用本地目录");
                clearPendingPickerState();
                removeSelf(act);
            }
        }

        @Override
        public void onActivityResult(int requestCode, int resultCode, Intent data) {
            super.onActivityResult(requestCode, resultCode, data);
            Activity act = getActivity();
            final WeakReference<Runnable> refreshRef = sPendingRefreshRef;
            final String pendingJson = sPendingExportJson;
            final String fallbackName = sPendingExportName != null ? sPendingExportName : "zzz_settings.json";
            clearPendingPickerState();
            try {
                if (act == null || resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
                    return;
                }
                final Uri uri = data.getData();
                final Context appCtx = act.getApplicationContext();

                if (requestCode == REQ_EXPORT_DOC) {
                    new Thread(() -> {
                        String payload = (pendingJson != null && !pendingJson.isEmpty())
                                ? pendingJson
                                : buildBackupJson();
                        String err = (payload == null) ? "生成配置备份失败" : writeTextToUri(appCtx, uri, payload);
                        String displayName = resolveDisplayName(appCtx, uri, fallbackName);
                        AppContext.runOnUIThread(() -> {
                            if (err == null) {
                                ToastHelper.show(appCtx, "已导出备份: " + displayName);
                                Runnable r = refreshRef != null ? refreshRef.get() : null;
                                if (r != null) r.run();
                            } else {
                                ToastHelper.show(appCtx, "导出失败: " + err);
                            }
                        });
                    }).start();
                } else if (requestCode == REQ_IMPORT_DOC) {
                    new Thread(() -> {
                        String displayName = resolveDisplayName(appCtx, uri, "外部备份文件");
                        String raw = readTextFromUri(appCtx, uri);
                        BackupPackage pkg = (raw != null) ? parseBackupJson(raw, displayName) : null;
                        AppContext.runOnUIThread(() -> {
                            if (pkg == null) {
                                ToastHelper.show(appCtx, "备份文件无效或过大");
                                return;
                            }
                            if (!act.isFinishing() && !act.isDestroyed()) {
                                Runnable r = refreshRef != null ? refreshRef.get() : null;
                                showImportConfirmDialog(act, pkg, false, r);
                            }
                        });
                    }).start();
                }
            } finally {
                if (act != null) {
                    removeSelf(act);
                }
            }
        }

        private void removeSelf(Activity act) {
            try {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    act.getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void clearPendingPickerState() {
        sPendingExportJson = null;
        sPendingExportName = null;
        sPendingRefreshRef = null;
    }

    private static String buildBackupJson() {
        try {
            Map<String, Object> entries = ConfigManager.exportAllEntries();
            JSONObject booleans = new JSONObject();
            JSONObject strings = new JSONObject();
            JSONObject ints = new JSONObject();
            JSONObject longs = new JSONObject();
            JSONObject floats = new JSONObject();
            JSONObject stringSets = new JSONObject();

            for (Map.Entry<String, Object> entry : entries.entrySet()) {
                String key = entry.getKey();
                Object val = entry.getValue();
                if (val instanceof Boolean) {
                    booleans.put(key, val);
                } else if (val instanceof String) {
                    strings.put(key, val);
                } else if (val instanceof Integer) {
                    ints.put(key, val);
                } else if (val instanceof Long) {
                    longs.put(key, val);
                } else if (val instanceof Float) {
                    floats.put(key, ((Float) val).doubleValue());
                } else if (val instanceof Set<?>) {
                    JSONArray arr = new JSONArray();
                    for (Object item : (Set<?>) val) {
                        if (item != null) arr.put(String.valueOf(item));
                    }
                    stringSets.put(key, arr);
                }
            }

            JSONObject configObj = new JSONObject();
            configObj.put("booleans", booleans);
            configObj.put("strings", strings);
            if (ints.length() > 0) configObj.put("ints", ints);
            if (longs.length() > 0) configObj.put("longs", longs);
            if (floats.length() > 0) configObj.put("floats", floats);
            if (stringSets.length() > 0) configObj.put("string_sets", stringSets);

            long now = System.currentTimeMillis();
            String nowFormatted = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(now));

            JSONObject root = new JSONObject();
            root.put("format", BACKUP_FORMAT);
            root.put("version", BACKUP_VERSION);
            root.put("app_version", ConfigManager.VERSION);
            root.put("exported_at", nowFormatted);
            root.put("exported_at_ms", now);
            root.put("config", configObj);

            return root.toString(2);
        } catch (Throwable t) {
            PLog.e(TAG, "序列化设置备份失败", t);
            return null;
        }
    }

    private static BackupPackage parseBackupJson(String rawText, String sourceName) {
        if (rawText == null) return null;
        String text = rawText;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        text = text.trim();
        if (!text.startsWith("{")) {
            return null;
        }

        try {
            JSONObject root = new JSONObject(text);
            if (!BACKUP_FORMAT.equals(root.optString("format", ""))) {
                return null;
            }
            int version = root.optInt("version", 0);
            if (version <= 0) {
                return null;
            }

            JSONObject cfg = root.optJSONObject("config");
            if (cfg == null) {
                return null;
            }

            Map<String, Object> entries = new LinkedHashMap<>();
            readTypedEntries(cfg.optJSONObject("booleans"), entries, TYPE_BOOLEAN);
            readTypedEntries(cfg.optJSONObject("strings"), entries, TYPE_STRING);
            readTypedEntries(cfg.optJSONObject("ints"), entries, TYPE_INT);
            readTypedEntries(cfg.optJSONObject("longs"), entries, TYPE_LONG);
            readTypedEntries(cfg.optJSONObject("floats"), entries, TYPE_FLOAT);
            readStringSetEntries(cfg.optJSONObject("string_sets"), entries);

            String appVer = root.optString("app_version", "");
            String exportedAt = root.optString("exported_at", "");
            int modCount = countDistinctEnabledModules(entries);
            int pluginCount = countEnabledPlugins(entries);

            return new BackupPackage(
                    version, appVer, exportedAt,
                    sourceName != null ? sourceName : "未知来源",
                    entries, modCount, pluginCount
            );
        } catch (Throwable t) {
            PLog.w(TAG, "解析设置备份失败: " + t.getMessage());
            return null;
        }
    }

    private static final int TYPE_BOOLEAN = 1;
    private static final int TYPE_STRING = 2;
    private static final int TYPE_INT = 3;
    private static final int TYPE_LONG = 4;
    private static final int TYPE_FLOAT = 5;

    private static void readTypedEntries(JSONObject obj, Map<String, Object> out, int valueType) {
        if (obj == null) return;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key == null || key.isEmpty()) continue;
            Object raw = obj.opt(key);
            if (raw == null || raw == JSONObject.NULL) continue;

            if (valueType == TYPE_BOOLEAN && raw instanceof Boolean) {
                out.put(key, raw);
            } else if (valueType == TYPE_STRING && raw instanceof String) {
                out.put(key, raw);
            } else if (valueType == TYPE_INT && raw instanceof Number) {
                out.put(key, ((Number) raw).intValue());
            } else if (valueType == TYPE_LONG && raw instanceof Number) {
                out.put(key, ((Number) raw).longValue());
            } else if (valueType == TYPE_FLOAT && raw instanceof Number) {
                out.put(key, ((Number) raw).floatValue());
            }
        }
    }

    private static void readStringSetEntries(JSONObject obj, Map<String, Object> out) {
        if (obj == null) return;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key == null || key.isEmpty()) continue;
            JSONArray arr = obj.optJSONArray(key);
            if (arr == null) continue;
            Set<String> set = new LinkedHashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item != null && item != JSONObject.NULL) {
                    set.add(String.valueOf(item));
                }
            }
            out.put(key, set);
        }
    }

    private static int countLiveEnabledModules() {
        int count = 0;
        try {
            for (IPatchModule m : ModuleManager.getModules()) {
                if (m.showInSettings() && m.isEnabled()) {
                    count++;
                }
            }
        } catch (Throwable ignored) {}
        return count;
    }

    private static int countDistinctEnabledModules(Map<String, Object> entries) {
        Set<String> counted = new HashSet<>();
        for (Map.Entry<String, Object> e : entries.entrySet()) {
            String key = e.getKey();
            if (key != null && key.startsWith("zzz_mod_on_") && Boolean.TRUE.equals(e.getValue())) {
                String modId = key.substring("zzz_mod_on_".length());
                String alias = ConfigManager.getAlias(modId);
                if (alias != null && counted.contains(alias)) {
                    continue;
                }
                counted.add(modId);
            }
        }
        return counted.size();
    }

    private static int countEnabledPlugins(Map<String, Object> entries) {
        int count = 0;
        for (Map.Entry<String, Object> e : entries.entrySet()) {
            String key = e.getKey();
            if (key != null && key.startsWith("zzz_plugin_on_") && Boolean.TRUE.equals(e.getValue())) {
                count++;
            }
        }
        return count;
    }

    private static String inspectBackupSummary(File f) {
        String raw = readTextFromFile(f);
        BackupPackage pkg = parseBackupJson(raw, f.getName());
        if (pkg == null) {
            return "格式无效";
        }
        return pkg.entries.size() + " 项配置 (" + pkg.enabledModules + " 个模块)";
    }

    private static String writeBackupToFile(File outFile, String jsonContent) {
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return "无法创建备份目录";
        }
        String oldKey = outFile.exists() ? buildSummaryCacheKey(outFile) : null;
        File tmpFile = new File(parent, outFile.getName() + ".tmp");
        try {
            if (tmpFile.exists()) tmpFile.delete();
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                fos.write(jsonContent.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.getFD().sync();
            }
            if (!tmpFile.renameTo(outFile)) {
                if (outFile.exists() && !outFile.delete()) {
                    tmpFile.delete();
                    return "无法覆盖旧备份文件";
                }
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.delete();
                    return "重命名文件失败";
                }
            }
            if (oldKey != null) {
                sSummaryCache.remove(oldKey);
            }
            PLog.i(TAG, "保存设置备份成功: " + outFile.getAbsolutePath());
            return null;
        } catch (Throwable t) {
            PLog.e(TAG, "保存设置备份异常", t);
            if (tmpFile.exists()) tmpFile.delete();
            return t.getMessage();
        }
    }

    private static String writeTextToUri(Context context, Uri uri, String text) {
        try {
            OutputStream os = null;
            try {
                os = context.getContentResolver().openOutputStream(uri, "wt");
            } catch (Throwable ignored) {}
            if (os == null) {
                os = context.getContentResolver().openOutputStream(uri);
            }
            if (os == null) {
                return "无法打开目标写入流";
            }
            try (OutputStream out = os) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            PLog.i(TAG, "导出设置备份到外部 URI 成功: " + uri);
            return null;
        } catch (Throwable t) {
            PLog.e(TAG, "写入外部 URI 失败", t);
            return t.getMessage();
        }
    }

    private static String readTextFromFile(File file) {
        if (file == null || !file.exists() || !file.isFile() || file.length() > MAX_IMPORT_BYTES) {
            return null;
        }
        try (InputStream is = new BufferedInputStream(new FileInputStream(file))) {
            return readStreamLimited(is);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readTextFromUri(Context context, Uri uri) {
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            return readStreamLimited(is);
        } catch (Throwable t) {
            PLog.w(TAG, "读取外部 URI 失败: " + t.getMessage());
            return null;
        }
    }

    private static String readStreamLimited(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int len;
        while ((len = is.read(buf)) != -1) {
            total += len;
            if (total > MAX_IMPORT_BYTES) {
                return null;
            }
            baos.write(buf, 0, len);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String resolveDisplayName(Context context, Uri uri, String fallback) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cursor.getString(idx);
                    if (name != null && !name.trim().isEmpty()) {
                        return name.trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        String last = uri != null ? uri.getLastPathSegment() : null;
        return (last != null && !last.trim().isEmpty()) ? last.trim() : fallback;
    }

    private static String readClipboardText(Context context) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence text = clip.getItemAt(0).coerceToText(context);
            return text != null ? text.toString() : null;
        } catch (Throwable t) {
            PLog.w(TAG, "读取剪贴板异常: " + t.getMessage());
            return null;
        }
    }

    private static String sanitizeJsonFileName(String rawInput, String defaultBase) {
        String name = rawInput != null ? rawInput.trim() : "";
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = defaultBase;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) {
            name = name + ".json";
        }
        return name;
    }

    private static File getBackupDir(Context context, boolean autoCreate) {
        return StorageHelper.getZzzSubDir(context, BACKUP_SUBDIR, autoCreate);
    }

    private static List<File> listBackupFiles(File backupDir) {
        if (backupDir == null || !backupDir.exists() || !backupDir.isDirectory()) {
            return Collections.emptyList();
        }
        File[] files = backupDir.listFiles();
        if (files == null || files.length == 0) {
            return Collections.emptyList();
        }
        List<File> list = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".json") && !f.getName().startsWith(".")) {
                list.add(f);
            }
        }
        Collections.sort(list, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return list;
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
    }
}