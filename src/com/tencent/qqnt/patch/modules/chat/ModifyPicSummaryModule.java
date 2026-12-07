package com.tencent.qqnt.patch.modules.chat;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.kernel.nativeinterface.MsgElement;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;
import com.tencent.qqnt.patch.util.ThemeHelper;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class ModifyPicSummaryModule implements IPatchModule {

    private static final String TAG = "PicSummary";
    private static final int MAX_SUMMARY_LENGTH = 30;

    public static final int MODE_FIXED = 0;
    public static final int MODE_LOCAL = 1;
    public static final int MODE_API   = 2;

    private static final String MODE_STR_FIXED = "fixed";
    private static final String MODE_STR_LOCAL = "local";
    private static final String MODE_STR_API   = "api";

    private static final String DEFAULT_SAMPLE_CONTENT = "[动画表情]\n[图片]\n[收到一张图片]\n";

    private static volatile String sCachedSummary = "";
    private static volatile String sCurrentSourceDesc = "";
    private static volatile String sLastError = "";

    private static final ExecutorService sNetWorker = Executors.newSingleThreadExecutor();
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static volatile boolean sIsFetching = false;
    private static final AtomicInteger sFetchGeneration = new AtomicInteger(0);
    private static final Random sRandom = new Random();

    private static final List<String> sLocalLines = new ArrayList<>();
    private static volatile long sLocalFileLastModified = -1L;
    private static volatile String sCurrentLocalFilePath = "";

    private static final class LocalDictStatus {
        final File defaultSummaryFile;
        final File resolvedFile;
        final boolean customPathInvalid;
        final List<String> lines;
        final String errorMessage;

        LocalDictStatus(File defaultSummaryFile, File resolvedFile,
                        boolean customPathInvalid, List<String> lines, String errorMessage) {
            this.defaultSummaryFile = defaultSummaryFile;
            this.resolvedFile = resolvedFile;
            this.customPathInvalid = customPathInvalid;
            this.lines = lines;
            this.errorMessage = errorMessage;
        }

        boolean isReady() {
            return !customPathInvalid && resolvedFile != null && !lines.isEmpty();
        }
    }

    private static final class ApiFetchResult {
        final boolean success;
        final String summary;
        final String errorMessage;

        ApiFetchResult(boolean success, String summary, String errorMessage) {
            this.success = success;
            this.summary = summary;
            this.errorMessage = errorMessage;
        }
    }

    @Override public String getId() { return "modify_pic_summary"; }
    @Override public String getName() { return "修改图片外显"; }

    @Override
    public String getSubName() {
        if (!isEnabled()) {
            return "自定义发送图片与大表情的外显文本";
        }

        int mode = resolveMode();
        String cached = sCachedSummary;

        if (mode == MODE_FIXED) {
            if (cached != null && !cached.isEmpty()) {
                return "固定文本: " + cached;
            }
            String fixed = truncateSummary(getEffectiveFixedText());
            if (!fixed.isEmpty()) {
                return "固定文本: " + fixed;
            }
            return "固定文本 (未设置)";
        }

        if (mode == MODE_LOCAL) {
            if (cached != null && !cached.isEmpty()) {
                String prefix = (sCurrentSourceDesc != null && !sCurrentSourceDesc.isEmpty())
                        ? sCurrentSourceDesc : "本地词库";
                return prefix + ": " + cached;
            }
            String err = (sLastError != null && !sLastError.isEmpty()) ? sLastError : "未找到本地词库";
            return "本地词库 (" + err + ")";
        }

        if (cached != null && !cached.isEmpty()) {
            return "网络 API: " + cached;
        }
        if (getEffectiveApiUrl().isEmpty()) {
            return "网络 API (未填写接口)";
        }
        if (sIsFetching) {
            return "网络 API (获取中...)";
        }
        if (sLastError != null && !sLastError.isEmpty()) {
            return "网络 API (获取失败)";
        }
        return "网络 API (待获取)";
    }

    @Override public boolean defaultEnabled() { return false; }
    @Override public boolean hasConfig() { return true; }

    @Override
    public void onInit(Context context) {
        if (isEnabled()) {
            fetchNextSummary();
        }
    }

    @Override
    public void onConfigReload() {
        reloadConfigFromStorage();
    }

    @Override
    public void setEnabled(boolean enabled) {
        IPatchModule.super.setEnabled(enabled);
        if (enabled) {
            fetchNextSummary(true, null);
        }
    }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        int mode = resolveMode();
        String rightText;

        if (mode == MODE_LOCAL) {
            rightText = (sCachedSummary == null || sCachedSummary.isEmpty()) ? "词库缺失" : "本地词库";
        } else if (mode == MODE_API) {
            rightText = getEffectiveApiUrl().isEmpty() ? "未设置" : "网络 API";
        } else {
            rightText = getEffectiveFixedText().isEmpty() ? "未设置" : "固定文本";
        }

        List<Object> items = new ArrayList<>();
        items.add(NativeSettingHelper.createClickable(
                cl, "  ↳ 图片外显配置", rightText, true, false,
                v -> onConfigClick(activity, onRefresh)
        ));
        return items;
    }

    @Override
    public void onSendMsg(ArrayList<MsgElement> elements) {
        if (!isEnabled() || elements == null || elements.isEmpty()) return;

        String summary = sCachedSummary;
        if ((summary == null || summary.isEmpty()) && resolveMode() == MODE_FIXED) {
            summary = truncateSummary(getEffectiveFixedText());
            sCachedSummary = summary;
        }
        if (summary == null || summary.isEmpty()) return;

        boolean hasPic = false;
        for (MsgElement element : elements) {
            if (element == null) continue;

            if (element.picElement != null) {
                element.picElement.summary = summary;
                hasPic = true;
            }

            try {
                if (element.marketFaceElement != null) {
                    element.marketFaceElement.faceName = summary;
                    hasPic = true;
                }
            } catch (Throwable ignored) {}
        }

        if (hasPic) {
            PLog.i(TAG, "成功注入图片/表情外显: " + summary);
            fetchNextSummary();
        }
    }

    public static void reloadConfigFromStorage() {
        sLocalFileLastModified = -1L;
        sCurrentLocalFilePath = "";
        fetchNextSummary(true, null);
    }

    public static void fetchNextSummary() {
        fetchNextSummary(false, null);
    }

    private static void fetchNextSummary(boolean force, Runnable onAsyncDone) {
        int mode = resolveMode();

        if (mode == MODE_LOCAL) {
            sFetchGeneration.incrementAndGet();
            sIsFetching = false;
            File resolved = resolveLocalTxtFile(getEffectiveLocalPath());
            if (resolved != null && resolved.exists() && resolved.isFile()) {
                loadFromLocalFile(resolved);
            } else {
                synchronized (ModifyPicSummaryModule.class) {
                    sLocalLines.clear();
                    sLocalFileLastModified = -1L;
                    sCurrentLocalFilePath = "";
                }
                sCachedSummary = "";
                sCurrentSourceDesc = "本地词库";
                String customPath = getEffectiveLocalPath();
                sLastError = customPath.isEmpty() ? "未找到词库文件" : "指定文件不存在";
                PLog.w(TAG, "本地词库模式已开启，但未找到有效 .txt 文件");
            }
            if (onAsyncDone != null) {
                sMainHandler.post(onAsyncDone);
            }
            return;
        }

        if (mode == MODE_API) {
            String apiUrl = getEffectiveApiUrl();
            String apiKey = getEffectiveApiKey();
            if (apiUrl.isEmpty() || !isHttpUrl(apiUrl)) {
                sFetchGeneration.incrementAndGet();
                sIsFetching = false;
                sCachedSummary = "";
                sCurrentSourceDesc = "网络 API";
                sLastError = "未填写有效接口";
                if (onAsyncDone != null) {
                    sMainHandler.post(onAsyncDone);
                }
                return;
            }
            if (force) {
                sCachedSummary = "";
                sLastError = "";
            }
            sCurrentSourceDesc = "网络 API";
            fetchFromHttpApi(apiUrl, apiKey, force, onAsyncDone);
            return;
        }

        sFetchGeneration.incrementAndGet();
        sIsFetching = false;
        String fixedText = getEffectiveFixedText();
        if (fixedText.isEmpty()) {
            sCachedSummary = "";
            sCurrentSourceDesc = "固定文本";
            sLastError = "未设置";
        } else {
            sCachedSummary = truncateSummary(fixedText);
            sCurrentSourceDesc = "固定文本";
            sLastError = "";
        }
        if (onAsyncDone != null) {
            sMainHandler.post(onAsyncDone);
        }
    }

    static int resolveMode() {
        String savedMode = safeTrim(ConfigManager.getPicSummaryMode());
        if (MODE_STR_FIXED.equals(savedMode)) return MODE_FIXED;
        if (MODE_STR_LOCAL.equals(savedMode)) return MODE_LOCAL;
        if (MODE_STR_API.equals(savedMode)) return MODE_API;

        if (ConfigManager.isPicSummaryUseLocal()) return MODE_LOCAL;
        String legacy = safeTrim(ConfigManager.getPicSummaryUrl());
        if (isHttpUrl(legacy)) return MODE_API;
        return MODE_FIXED;
    }

    private static String modeToString(int mode) {
        if (mode == MODE_LOCAL) return MODE_STR_LOCAL;
        if (mode == MODE_API) return MODE_STR_API;
        return MODE_STR_FIXED;
    }

    static String getEffectiveFixedText() {
        if (!safeTrim(ConfigManager.getPicSummaryMode()).isEmpty()) {
            return safeTrim(ConfigManager.getPicSummaryFixedText());
        }
        String explicit = safeTrim(ConfigManager.getPicSummaryFixedText());
        if (!explicit.isEmpty()) return explicit;
        String legacy = safeTrim(ConfigManager.getPicSummaryUrl());
        if (!legacy.isEmpty() && !isHttpUrl(legacy) && !(ConfigManager.isPicSummaryUseLocal() && isTxtPath(legacy))) {
            return legacy;
        }
        return "";
    }

    static String getEffectiveLocalPath() {
        if (!safeTrim(ConfigManager.getPicSummaryMode()).isEmpty()) {
            return safeTrim(ConfigManager.getPicSummaryLocalPath());
        }
        String explicit = safeTrim(ConfigManager.getPicSummaryLocalPath());
        if (!explicit.isEmpty()) return explicit;
        String legacy = safeTrim(ConfigManager.getPicSummaryUrl());
        if (ConfigManager.isPicSummaryUseLocal() && isTxtPath(legacy)) {
            return legacy;
        }
        return "";
    }

    static String getEffectiveApiUrl() {
        if (!safeTrim(ConfigManager.getPicSummaryMode()).isEmpty()) {
            return safeTrim(ConfigManager.getPicSummaryApiUrl());
        }
        String explicit = safeTrim(ConfigManager.getPicSummaryApiUrl());
        if (!explicit.isEmpty()) return explicit;
        String legacy = safeTrim(ConfigManager.getPicSummaryUrl());
        if (isHttpUrl(legacy)) return legacy;
        return "";
    }

    private static String getEffectiveApiKey() {
        return safeTrim(ConfigManager.getPicSummaryKey());
    }

    private static boolean isHttpUrl(String text) {
        if (text == null) return false;
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static boolean isTxtPath(String text) {
        if (text == null) return false;
        return text.trim().toLowerCase(Locale.ROOT).endsWith(".txt");
    }

    private static String safeTrim(String text) {
        return text == null ? "" : text.trim();
    }

    private static File resolveLocalTxtFile(String customPath) {
        String trimmed = safeTrim(customPath);
        if (!trimmed.isEmpty()) {
            if (!isTxtPath(trimmed)) return null;
            File f = new File(trimmed);
            return (f.exists() && f.isFile()) ? f : null;
        }

        try {
            File zzzDir = StorageHelper.getZzzDir(null);
            if (zzzDir != null && zzzDir.exists() && zzzDir.isDirectory()) {
                File defaultTxt = new File(zzzDir, "summary.txt");
                if (defaultTxt.exists() && defaultTxt.isFile()) {
                    return defaultTxt;
                }

                File[] files = zzzDir.listFiles();
                if (files != null && files.length > 0) {
                    Arrays.sort(files, Comparator.comparing(File::getName));
                    for (File f : files) {
                        if (f != null && f.isFile() && isTxtPath(f.getName()) && !f.getName().startsWith(".")) {
                            return f;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "访问默认词库目录异常: " + t.getMessage());
        }
        return null;
    }

    private static List<String> readLinesFromFile(File txtFile) throws Exception {
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(txtFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                line = line.trim();
                if (!line.isEmpty()) {
                    lines.add(line);
                }
            }
        }
        return lines;
    }

    private static LocalDictStatus inspectLocalDictionary(Context context, String customPath) {
        File defaultSummary = null;
        try {
            File zzzDir = StorageHelper.getZzzDir(context);
            if (zzzDir != null) {
                defaultSummary = new File(zzzDir, "summary.txt");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "获取默认词库路径异常: " + t.getMessage());
        }
        String trimmed = safeTrim(customPath);

        if (!trimmed.isEmpty()) {
            if (!isTxtPath(trimmed)) {
                return new LocalDictStatus(defaultSummary, null, true,
                        Collections.emptyList(), "文件路径需要以 .txt 结尾");
            }
            File f = new File(trimmed);
            if (!f.exists() || !f.isFile()) {
                return new LocalDictStatus(defaultSummary, null, true,
                        Collections.emptyList(), "找不到指定的 .txt 文件");
            }
            try {
                List<String> lines = readLinesFromFile(f);
                String err = lines.isEmpty() ? "文件里没有内容" : "";
                return new LocalDictStatus(defaultSummary, f, false, lines, err);
            } catch (Throwable t) {
                return new LocalDictStatus(defaultSummary, f, false,
                        Collections.emptyList(), "读取失败: " + t.getMessage());
            }
        }

        File resolved = resolveLocalTxtFile("");
        if (resolved == null) {
            return new LocalDictStatus(defaultSummary, null, false,
                    Collections.emptyList(), "未找到词库文件");
        }
        try {
            List<String> lines = readLinesFromFile(resolved);
            String err = lines.isEmpty() ? "词库文件为空" : "";
            return new LocalDictStatus(defaultSummary, resolved, false, lines, err);
        } catch (Throwable t) {
            return new LocalDictStatus(defaultSummary, resolved, false,
                    Collections.emptyList(), "读取失败: " + t.getMessage());
        }
    }

    private static synchronized void loadFromLocalFile(File txtFile) {
        try {
            long lastMod = txtFile.lastModified();
            String absPath = txtFile.getAbsolutePath();
            if (lastMod != sLocalFileLastModified || !absPath.equals(sCurrentLocalFilePath) || sLocalLines.isEmpty()) {
                List<String> loaded = readLinesFromFile(txtFile);
                sLocalLines.clear();
                sLocalLines.addAll(loaded);
                sLocalFileLastModified = lastMod;
                sCurrentLocalFilePath = absPath;
                PLog.i(TAG, "装载本地词库 [" + txtFile.getName() + "] 成功，有效行数: " + sLocalLines.size());
            }

            if (!sLocalLines.isEmpty()) {
                int index = sRandom.nextInt(sLocalLines.size());
                String picked = sLocalLines.get(index);
                sCachedSummary = truncateSummary(picked);
                sCurrentSourceDesc = "本地词库(" + txtFile.getName() + ")";
                sLastError = "";
            } else {
                sCachedSummary = "";
                sCurrentSourceDesc = "本地词库(" + txtFile.getName() + ")";
                sLastError = "词库文件为空";
            }
        } catch (Throwable t) {
            sCachedSummary = "";
            sLastError = "读取异常";
            PLog.e(TAG, "读取本地词库异常", t);
        }
    }

    private static void fetchFromHttpApi(String apiUrl, String apiKey, boolean force, Runnable onAsyncDone) {
        if (!force && sIsFetching) return;

        final int generation = force ? sFetchGeneration.incrementAndGet() : sFetchGeneration.get();
        sIsFetching = true;

        sNetWorker.execute(() -> {
            try {
                ApiFetchResult result = requestApiSummary(apiUrl, apiKey);
                if (generation != sFetchGeneration.get()) {
                    return;
                }
                if (result.success) {
                    sCachedSummary = result.summary;
                    sLastError = "";
                    PLog.d(TAG, "预拉取下条 API 外显: " + sCachedSummary);
                } else {
                    sLastError = result.errorMessage;
                    if (force) {
                        sCachedSummary = "";
                    }
                    PLog.w(TAG, "拉取 API 图片外显失败: " + result.errorMessage);
                }
            } finally {
                if (generation == sFetchGeneration.get()) {
                    sIsFetching = false;
                }
                if (onAsyncDone != null) {
                    sMainHandler.post(onAsyncDone);
                }
            }
        });
    }

    private static ApiFetchResult requestApiSummary(String apiUrl, String apiKey) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(apiUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) QQNT-Patcher");
            conn.setRequestProperty("Accept", "*/*");

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new ApiFetchResult(false, "", "HTTP " + code);
            }

            StringBuilder sb = new StringBuilder();
            try (InputStream is = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }

            String response = sb.toString().trim();
            if (response.isEmpty()) {
                return new ApiFetchResult(false, "", "接口返回为空");
            }

            String extracted;
            if (!apiKey.isEmpty()) {
                Object json;
                if (response.startsWith("[")) {
                    json = new JSONArray(response);
                } else if (response.startsWith("{")) {
                    json = new JSONObject(response);
                } else {
                    return new ApiFetchResult(false, "", "返回内容不是 JSON");
                }
                Object val = findFirstValueByKey(json, apiKey);
                if (val == null || val == JSONObject.NULL) {
                    return new ApiFetchResult(false, "", "未找到字段 " + apiKey);
                }
                extracted = val.toString().trim();
                if (extracted.isEmpty()) {
                    return new ApiFetchResult(false, "", "字段 " + apiKey + " 为空");
                }
            } else {
                extracted = response;
            }

            return new ApiFetchResult(true, truncateSummary(extracted), "");
        } catch (Throwable t) {
            String msg = t.getMessage();
            return new ApiFetchResult(false, "", (msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName());
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    static Object findFirstValueByKey(Object json, String targetKey) {
        if (json == null || targetKey == null || targetKey.isEmpty()) return null;
        if (json instanceof JSONObject) {
            JSONObject obj = (JSONObject) json;
            if (obj.has(targetKey)) {
                return obj.opt(targetKey);
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object child = obj.opt(k);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    Object res = findFirstValueByKey(child, targetKey);
                    if (res != null) return res;
                }
            }
        } else if (json instanceof JSONArray) {
            JSONArray arr = (JSONArray) json;
            for (int i = 0; i < arr.length(); i++) {
                Object child = arr.opt(i);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    Object res = findFirstValueByKey(child, targetKey);
                    if (res != null) return res;
                }
            }
        }
        return null;
    }

    @Override
    public void onConfigClick(Activity activity, Runnable onSaved) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        final boolean isNight = ThemeHelper.isNightMode();
        final int[] selectedMode = new int[]{ resolveMode() };
        final Dialog[] dialogRef = new Dialog[1];

        SettingDialogBuilder builder = SettingDialogBuilder.build(activity, "设置图片外显");

        final LinearLayout fixedPanel = new LinearLayout(activity);
        final LinearLayout localPanel = new LinearLayout(activity);
        final LinearLayout apiPanel = new LinearLayout(activity);

        final EditText[] etFixedRef = new EditText[1];
        final EditText[] etLocalRef = new EditText[1];
        final EditText[] etApiUrlRef = new EditText[1];
        final EditText[] etApiKeyRef = new EditText[1];
        final Runnable[] refreshLocalCardRef = new Runnable[1];

        Runnable switchPanel = () -> {
            int mode = selectedMode[0];
            fixedPanel.setVisibility(mode == MODE_FIXED ? View.VISIBLE : View.GONE);
            localPanel.setVisibility(mode == MODE_LOCAL ? View.VISIBLE : View.GONE);
            apiPanel.setVisibility(mode == MODE_API ? View.VISIBLE : View.GONE);
            if (mode == MODE_LOCAL && refreshLocalCardRef[0] != null) {
                refreshLocalCardRef[0].run();
            }
        };

        builder.addCustomView(buildModeTabs(activity, builder, selectedMode, switchPanel));

        buildFixedPanel(activity, builder, isNight, fixedPanel, getEffectiveFixedText(), etFixedRef);
        buildLocalPanel(activity, builder, isNight, localPanel, getEffectiveLocalPath(), etLocalRef, refreshLocalCardRef);
        buildApiPanel(activity, builder, apiPanel, getEffectiveApiUrl(), getEffectiveApiKey(),
                etApiUrlRef, etApiKeyRef, dialogRef);

        builder.addCustomView(fixedPanel);
        builder.addCustomView(localPanel);
        builder.addCustomView(apiPanel);

        switchPanel.run();

        builder.setNegativeButton("取消", null);
        builder.setPositiveButton("保存并更新", dialog -> {
            int mode = selectedMode[0];
            String fixedText = readTrimmed(etFixedRef[0]);
            String localPath = readTrimmed(etLocalRef[0]);
            String apiUrl = readTrimmed(etApiUrlRef[0]);
            String apiKey = readTrimmed(etApiKeyRef[0]);

            if (mode == MODE_FIXED) {
                if (fixedText.isEmpty()) {
                    ToastHelper.show(activity, "请输入外显文字");
                    if (etFixedRef[0] != null) etFixedRef[0].requestFocus();
                    return;
                }
            } else if (mode == MODE_LOCAL) {
                if (!localPath.isEmpty()) {
                    LocalDictStatus st = inspectLocalDictionary(activity, localPath);
                    if (st.customPathInvalid) {
                        ToastHelper.show(activity, st.errorMessage);
                        if (etLocalRef[0] != null) etLocalRef[0].requestFocus();
                        return;
                    }
                }
            } else {
                if (apiUrl.isEmpty() || !isHttpUrl(apiUrl)) {
                    ToastHelper.show(activity, "请输入 http:// 或 https:// 开头的地址");
                    if (etApiUrlRef[0] != null) etApiUrlRef[0].requestFocus();
                    return;
                }
            }

            ConfigManager.setPicSummaryMode(modeToString(mode));
            ConfigManager.setPicSummaryFixedText(fixedText);
            ConfigManager.setPicSummaryLocalPath(localPath);
            ConfigManager.setPicSummaryApiUrl(apiUrl);
            ConfigManager.setPicSummaryKey(apiKey);

            // 同步旧版配置键以保持兼容
            ConfigManager.setPicSummaryUseLocal(mode == MODE_LOCAL);
            ConfigManager.setPicSummaryUrl(mode == MODE_LOCAL ? localPath : (mode == MODE_API ? apiUrl : fixedText));

            sLocalFileLastModified = -1L;
            sCurrentLocalFilePath = "";
            sLastError = "";
            sCachedSummary = "";

            dialog.dismiss();

            if (mode == MODE_API) {
                ToastHelper.show(activity, "已保存图片外显配置");
                fetchNextSummary(true, () -> {
                    if (!activity.isFinishing() && !activity.isDestroyed() && onSaved != null) {
                        onSaved.run();
                    }
                });
                if (onSaved != null) onSaved.run();
            } else if (mode == MODE_LOCAL) {
                fetchNextSummary(true, null);
                if (sCachedSummary == null || sCachedSummary.isEmpty()) {
                    ToastHelper.show(activity, "已保存，但当前未找到词库内容");
                } else {
                    ToastHelper.show(activity, "已保存图片外显配置");
                }
                if (onSaved != null) onSaved.run();
            } else {
                fetchNextSummary(true, null);
                ToastHelper.show(activity, "已保存图片外显配置");
                if (onSaved != null) onSaved.run();
            }
        });

        dialogRef[0] = builder.show();
    }

    private static View buildModeTabs(
            Activity activity,
            SettingDialogBuilder builder,
            int[] selectedMode,
            Runnable onModeChanged
    ) {
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.HORIZONTAL);
        int pad = SettingDialogBuilder.dp2px(activity, 3f);
        container.setPadding(pad, pad, pad, pad);

        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(builder.inputBgColor);
        trackBg.setCornerRadius(SettingDialogBuilder.dp2px(activity, 11f));
        trackBg.setStroke(SettingDialogBuilder.dp2px(activity, 1f), builder.strokeColor);
        container.setBackground(trackBg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = SettingDialogBuilder.dp2px(activity, 12f);
        container.setLayoutParams(lp);

        String[] titles = new String[]{ "固定文本", "本地词库", "网络 API" };
        final TextView[] tabViews = new TextView[titles.length];

        Runnable refreshTabs = () -> {
            for (int i = 0; i < tabViews.length; i++) {
                boolean active = (i == selectedMode[0]);
                TextView tv = tabViews[i];
                GradientDrawable tabBg = new GradientDrawable();
                tabBg.setCornerRadius(SettingDialogBuilder.dp2px(activity, 8.5f));
                tabBg.setColor(active ? builder.accentColor : Color.TRANSPARENT);
                tv.setBackground(tabBg);
                tv.setTextColor(active ? Color.WHITE : builder.subTextColor);
                tv.getPaint().setFakeBoldText(active);
                tv.invalidate();
            }
        };

        for (int i = 0; i < titles.length; i++) {
            final int idx = i;
            TextView tv = new TextView(activity);
            tv.setText(titles[i]);
            tv.setTextSize(13f);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);

            LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                    0, SettingDialogBuilder.dp2px(activity, 36f), 1f);
            if (i > 0) {
                tabLp.leftMargin = SettingDialogBuilder.dp2px(activity, 3f);
            }
            tv.setLayoutParams(tabLp);
            tv.setOnClickListener(v -> {
                if (selectedMode[0] == idx) return;
                selectedMode[0] = idx;
                refreshTabs.run();
                if (onModeChanged != null) onModeChanged.run();
            });

            tabViews[i] = tv;
            container.addView(tv);
        }

        refreshTabs.run();
        return container;
    }

    private static void buildFixedPanel(
            Activity activity,
            SettingDialogBuilder builder,
            boolean isNight,
            LinearLayout panel,
            String initialText,
            EditText[] outInput
    ) {
        panel.setOrientation(LinearLayout.VERTICAL);

        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 6f));

        TextView tvLabel = new TextView(activity);
        tvLabel.setText("外显文字");
        tvLabel.setTextSize(12.5f);
        tvLabel.getPaint().setFakeBoldText(true);
        tvLabel.setTextColor(builder.textColor);
        headerRow.addView(tvLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvCount = new TextView(activity);
        tvCount.setTextSize(12f);
        headerRow.addView(tvCount);
        panel.addView(headerRow);

        EditText etFixed = createStyledEditText(activity, builder, "输入外显文字，如：[动画表情]", initialText);
        panel.addView(etFixed);
        outInput[0] = etFixed;

        Runnable updateCount = () -> {
            int len = readTrimmed(etFixed).length();
            if (len > MAX_SUMMARY_LENGTH) {
                tvCount.setText(len + "/" + MAX_SUMMARY_LENGTH + " (超出部分将截断)");
                tvCount.setTextColor(isNight ? Color.parseColor("#E6A23C") : Color.parseColor("#D46B08"));
            } else {
                tvCount.setText(len + "/" + MAX_SUMMARY_LENGTH);
                tvCount.setTextColor(builder.subTextColor);
            }
        };

        etFixed.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateCount.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        updateCount.run();
    }

    private static void buildLocalPanel(
            Activity activity,
            SettingDialogBuilder builder,
            boolean isNight,
            LinearLayout panel,
            String initialPath,
            EditText[] outInput,
            Runnable[] outRefresh
    ) {
        panel.setOrientation(LinearLayout.VERTICAL);

        TextView tvPath = new TextView(activity);
        tvPath.setTextSize(12f);
        tvPath.setTextColor(builder.greenColor);
        tvPath.setLineSpacing(SettingDialogBuilder.dp2px(activity, 2f), 1f);
        tvPath.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 8f));
        panel.addView(tvPath);

        LinearLayout statusCard = new LinearLayout(activity);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = SettingDialogBuilder.dp2px(activity, 10f);
        statusCard.setLayoutParams(cardLp);
        panel.addView(statusCard);

        panel.addView(createSectionLabel(activity, builder, "自定义路径", 0, 6));

        EditText etPath = createStyledEditText(activity, builder, "留空默认读 zzz/summary.txt", initialPath);
        panel.addView(etPath);
        outInput[0] = etPath;

        Runnable refreshCard = () -> renderLocalStatus(
                activity, builder, isNight, tvPath, statusCard, etPath, outRefresh);
        outRefresh[0] = refreshCard;

        etPath.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refreshCard.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        refreshCard.run();
    }

    private static void renderLocalStatus(
            Activity activity,
            SettingDialogBuilder builder,
            boolean isNight,
            TextView tvPath,
            LinearLayout card,
            EditText etPath,
            Runnable[] selfRefresh
    ) {
        String customPath = readTrimmed(etPath);
        LocalDictStatus status = inspectLocalDictionary(activity, customPath);

        final String copyPath;
        if (status.resolvedFile != null) {
            copyPath = status.resolvedFile.getAbsolutePath();
        } else if (!customPath.isEmpty()) {
            copyPath = customPath;
        } else if (status.defaultSummaryFile != null) {
            copyPath = status.defaultSummaryFile.getAbsolutePath();
        } else {
            copyPath = "zzz/summary.txt";
        }
        tvPath.setText("[词库路径] " + copyPath + " (点击复制)");
        tvPath.setOnClickListener(v -> {
            UiUtils.copyToClipboard(activity, "pic_summary_path", copyPath);
            ToastHelper.show(activity, "已复制路径");
        });

        card.removeAllViews();
        int padH = SettingDialogBuilder.dp2px(activity, 12f);
        int padV = SettingDialogBuilder.dp2px(activity, 10f);
        card.setPadding(padH, padV, padH, padV);

        if (status.isReady()) {
            applyCardStyle(activity, card,
                    isNight ? Color.parseColor("#162B1D") : Color.parseColor("#EEFBF1"),
                    isNight ? Color.parseColor("#2B5A38") : Color.parseColor("#B7EB8F"));

            TextView tvTitle = new TextView(activity);
            tvTitle.setText("✔ 已加载 " + status.resolvedFile.getName() + "（" + status.lines.size() + " 条）");
            tvTitle.setTextSize(13f);
            tvTitle.getPaint().setFakeBoldText(true);
            tvTitle.setTextColor(isNight ? Color.parseColor("#73D13D") : Color.parseColor("#237804"));
            card.addView(tvTitle);
            return;
        }

        boolean isError = status.customPathInvalid;
        applyCardStyle(activity, card,
                isError ? (isNight ? Color.parseColor("#2F1918") : Color.parseColor("#FFF2F0"))
                        : (isNight ? Color.parseColor("#2E2415") : Color.parseColor("#FFFBE6")),
                isError ? (isNight ? Color.parseColor("#5C2826") : Color.parseColor("#FFCCC7"))
                        : (isNight ? Color.parseColor("#59421A") : Color.parseColor("#FFE58F")));

        TextView tvTitle = new TextView(activity);
        tvTitle.setTextSize(13f);
        tvTitle.getPaint().setFakeBoldText(true);
        tvTitle.setTextColor(isError ? builder.dangerColor
                : (isNight ? Color.parseColor("#E6A23C") : Color.parseColor("#D46B08")));

        TextView tvDesc = new TextView(activity);
        tvDesc.setTextSize(11.5f);
        tvDesc.setTextColor(builder.subTextColor);
        tvDesc.setLineSpacing(SettingDialogBuilder.dp2px(activity, 2f), 1f);
        tvDesc.setPadding(0, SettingDialogBuilder.dp2px(activity, 3f), 0, SettingDialogBuilder.dp2px(activity, 8f));

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        if (status.customPathInvalid) {
            tvTitle.setText(status.errorMessage);
            tvDesc.setText("请检查下方路径，或清空改用默认目录");

            btnRow.addView(createCompactButton(activity, builder, "清空路径", builder.accentColor, v -> {
                etPath.setText("");
            }), createWeightedButtonLp(activity, false));

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, true));
        } else if (status.resolvedFile != null) {
            tvTitle.setText("词库文件为空：" + status.resolvedFile.getName());
            tvDesc.setText("在文件里每行写一条外显文字即可，也可以直接写入示例");

            btnRow.addView(createCompactButton(activity, builder, "写入示例", builder.accentColor, v -> {
                if (writeSampleDictFile(activity, status.resolvedFile)) {
                    sLocalFileLastModified = -1L;
                    if (selfRefresh[0] != null) selfRefresh[0].run();
                }
            }), createWeightedButtonLp(activity, false));

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, true));
        } else {
            tvTitle.setText("未找到本地词库，当前模式不会生效");
            tvDesc.setText("把 .txt 文件放进 zzz 目录（每行一条），或直接生成示例文件");

            if (status.defaultSummaryFile != null) {
                btnRow.addView(createCompactButton(activity, builder, "生成 summary.txt", builder.accentColor, v -> {
                    if (writeSampleDictFile(activity, status.defaultSummaryFile)) {
                        sLocalFileLastModified = -1L;
                        if (selfRefresh[0] != null) selfRefresh[0].run();
                    }
                }), createWeightedButtonLp(activity, false));
            }

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, status.defaultSummaryFile != null));
        }

        card.addView(tvTitle);
        card.addView(tvDesc);
        card.addView(btnRow);
    }

    private static boolean writeSampleDictFile(Activity activity, File targetFile) {
        try {
            File parent = targetFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(targetFile, false)) {
                fos.write(DEFAULT_SAMPLE_CONTENT.getBytes(StandardCharsets.UTF_8));
            }
            ToastHelper.show(activity, "已写入 " + targetFile.getName());
            return true;
        } catch (Throwable t) {
            PLog.e(TAG, "写入示例词库失败", t);
            ToastHelper.show(activity, "写入失败: " + t.getMessage());
            return false;
        }
    }

    private static void buildApiPanel(
            Activity activity,
            SettingDialogBuilder builder,
            LinearLayout panel,
            String initialUrl,
            String initialKey,
            EditText[] outUrl,
            EditText[] outKey,
            Dialog[] dialogRef
    ) {
        panel.setOrientation(LinearLayout.VERTICAL);

        panel.addView(createSectionLabel(activity, builder, "接口地址", 0, 6));
        EditText etUrl = createStyledEditText(activity, builder, "http:// 或 https://", initialUrl);
        panel.addView(etUrl);
        outUrl[0] = etUrl;

        panel.addView(createSectionLabel(activity, builder, "JSON 提取字段", 2, 6));
        EditText etKey = createStyledEditText(activity, builder, "留空直接取完整响应", initialKey);
        panel.addView(etKey);
        outKey[0] = etKey;

        TextView btnTest = new TextView(activity);
        btnTest.setText("测试接口");
        btnTest.setTextSize(13f);
        btnTest.getPaint().setFakeBoldText(true);
        btnTest.setTextColor(builder.accentColor);
        btnTest.setGravity(Gravity.CENTER);
        int padV = SettingDialogBuilder.dp2px(activity, 10f);
        btnTest.setPadding(0, padV, 0, padV);
        applyCardStyle(activity, btnTest, builder.cardBgColor, builder.strokeColor);

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = SettingDialogBuilder.dp2px(activity, 2f);
        btnLp.bottomMargin = SettingDialogBuilder.dp2px(activity, 4f);
        btnTest.setLayoutParams(btnLp);

        final AtomicInteger testSeq = new AtomicInteger(0);
        btnTest.setOnClickListener(v -> {
            String url = readTrimmed(etUrl);
            String key = readTrimmed(etKey);
            if (url.isEmpty() || !isHttpUrl(url)) {
                ToastHelper.show(activity, "请输入 http:// 或 https:// 开头的地址");
                return;
            }

            final int seq = testSeq.incrementAndGet();
            btnTest.setEnabled(false);
            btnTest.setText("请求中...");
            btnTest.setAlpha(0.6f);

            sNetWorker.execute(() -> {
                ApiFetchResult res = requestApiSummary(url, key);
                sMainHandler.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (dialogRef[0] != null && !dialogRef[0].isShowing()) return;
                    if (seq != testSeq.get()) return;

                    btnTest.setEnabled(true);
                    btnTest.setText("测试接口");
                    btnTest.setAlpha(1.0f);
                    if (res.success) {
                        ToastHelper.show(activity, "测试成功: " + res.summary);
                    } else {
                        ToastHelper.show(activity, "获取失败: " + res.errorMessage);
                    }
                });
            });
        });

        panel.addView(btnTest);
    }

    private static TextView createSectionLabel(
            Activity activity,
            SettingDialogBuilder builder,
            String text,
            int topDp,
            int bottomDp
    ) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(builder.textColor);
        tv.setPadding(
                SettingDialogBuilder.dp2px(activity, 2f),
                SettingDialogBuilder.dp2px(activity, topDp),
                SettingDialogBuilder.dp2px(activity, 2f),
                SettingDialogBuilder.dp2px(activity, bottomDp)
        );
        return tv;
    }

    private static EditText createStyledEditText(
            Activity activity,
            SettingDialogBuilder builder,
            String hint,
            String initialText
    ) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        et.setHintTextColor(builder.subTextColor);
        et.setText(initialText != null ? initialText : "");
        et.setTextColor(builder.textColor);
        et.setTextSize(13f);
        et.setSingleLine(true);
        et.setPadding(SettingDialogBuilder.dp2px(activity, 12f), 0, SettingDialogBuilder.dp2px(activity, 12f), 0);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(builder.inputBgColor);
        bg.setCornerRadius(SettingDialogBuilder.dp2px(activity, 10f));
        et.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SettingDialogBuilder.dp2px(activity, 44f));
        lp.bottomMargin = SettingDialogBuilder.dp2px(activity, 8f);
        et.setLayoutParams(lp);
        return et;
    }

    private static TextView createCompactButton(
            Activity activity,
            SettingDialogBuilder builder,
            String text,
            int textColor,
            View.OnClickListener onClick
    ) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(textColor);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(SettingDialogBuilder.dp2px(activity, 6f), SettingDialogBuilder.dp2px(activity, 7f),
                SettingDialogBuilder.dp2px(activity, 6f), SettingDialogBuilder.dp2px(activity, 7f));

        GradientDrawable gd = new GradientDrawable();
        gd.setColor(builder.bgColor);
        gd.setCornerRadius(SettingDialogBuilder.dp2px(activity, 8f));
        gd.setStroke(SettingDialogBuilder.dp2px(activity, 1f), builder.strokeColor);
        tv.setBackground(gd);

        tv.setOnClickListener(onClick);
        return tv;
    }

    private static LinearLayout.LayoutParams createWeightedButtonLp(Activity activity, boolean withLeftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (withLeftGap) {
            lp.leftMargin = SettingDialogBuilder.dp2px(activity, 6f);
        }
        return lp;
    }

    private static void applyCardStyle(Activity activity, View v, int fillColor, int borderColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(SettingDialogBuilder.dp2px(activity, 10f));
        gd.setStroke(SettingDialogBuilder.dp2px(activity, 1f), borderColor);
        v.setBackground(gd);
    }

    private static String readTrimmed(EditText et) {
        if (et == null || et.getText() == null) return "";
        return et.getText().toString().trim();
    }

    static String truncateSummary(String text) {
        if (text == null) return "";
        return text.length() <= MAX_SUMMARY_LENGTH ? text : text.substring(0, MAX_SUMMARY_LENGTH);
    }
}
