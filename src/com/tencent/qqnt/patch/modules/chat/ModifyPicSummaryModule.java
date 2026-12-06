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

    private static final String DEFAULT_SAMPLE_CONTENT = "[动画表情]\n[图片]\n[来自神秘星球的图片]\n";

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
        final boolean customPathProvided;
        final boolean customPathInvalid;
        final List<String> lines;
        final String errorMessage;

        LocalDictStatus(File defaultSummaryFile, File resolvedFile, boolean customPathProvided,
                        boolean customPathInvalid, List<String> lines, String errorMessage) {
            this.defaultSummaryFile = defaultSummaryFile;
            this.resolvedFile = resolvedFile;
            this.customPathProvided = customPathProvided;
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
                return "[固定文本] " + cached;
            }
            String fixed = truncateSummary(getEffectiveFixedText());
            if (!fixed.isEmpty()) {
                return "[固定文本] " + fixed;
            }
            return "[未生效] 未填写固定文本，请点击下方配置";
        }

        if (mode == MODE_LOCAL) {
            if (cached != null && !cached.isEmpty()) {
                String prefix = (sCurrentSourceDesc != null && !sCurrentSourceDesc.isEmpty())
                        ? sCurrentSourceDesc : "本地词库";
                return "[" + prefix + "] " + cached;
            }
            String err = (sLastError != null && !sLastError.isEmpty()) ? sLastError : "未找到本地词库";
            return "[未生效] " + err + "，请点击下方配置";
        }

        if (cached != null && !cached.isEmpty()) {
            return "[网络 API] " + cached;
        }
        if (getEffectiveApiUrl().isEmpty()) {
            return "[未生效] 未填写接口地址，请点击下方配置";
        }
        if (sIsFetching) {
            return "[网络 API] 正在获取外显文本...";
        }
        if (sLastError != null && !sLastError.isEmpty()) {
            return "[未生效] API 获取失败: " + sLastError;
        }
        return "[网络 API] 等待获取，点击下方可配置或测试";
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
        boolean needsAttention = false;

        if (mode == MODE_LOCAL) {
            if (sCachedSummary == null || sCachedSummary.isEmpty()) {
                rightText = "词库异常";
                needsAttention = true;
            } else {
                rightText = "本地词库";
            }
        } else if (mode == MODE_API) {
            if (getEffectiveApiUrl().isEmpty()) {
                rightText = "未设置";
                needsAttention = true;
            } else if ((sCachedSummary == null || sCachedSummary.isEmpty())
                    && !sIsFetching && sLastError != null && !sLastError.isEmpty()) {
                rightText = "获取失败";
                needsAttention = true;
            } else {
                rightText = "网络 API";
            }
        } else {
            if (getEffectiveFixedText().isEmpty()) {
                rightText = "未设置";
                needsAttention = true;
            } else {
                rightText = "固定文本";
            }
        }

        List<Object> items = new ArrayList<>();
        items.add(NativeSettingHelper.createClickable(
                cl, "  ↳ 图片外显配置", rightText, true, needsAttention,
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
                sCurrentSourceDesc = "未找到本地词库";
                String customPath = getEffectiveLocalPath();
                sLastError = customPath.isEmpty() ? "未找到本地词库" : "指定词库文件不存在";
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
                sLastError = "未配置有效接口地址";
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

        // MODE_FIXED
        sFetchGeneration.incrementAndGet();
        sIsFetching = false;
        String fixedText = getEffectiveFixedText();
        if (fixedText.isEmpty()) {
            sCachedSummary = "";
            sCurrentSourceDesc = "固定文本";
            sLastError = "未设置固定文本";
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

        // 兼容旧版本配置（或旧版设置备份恢复）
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
                return new LocalDictStatus(defaultSummary, null, true, true,
                        Collections.emptyList(), "自定义路径需以 .txt 结尾");
            }
            File f = new File(trimmed);
            if (!f.exists() || !f.isFile()) {
                return new LocalDictStatus(defaultSummary, null, true, true,
                        Collections.emptyList(), "指定的 .txt 文件不存在");
            }
            try {
                List<String> lines = readLinesFromFile(f);
                String err = lines.isEmpty() ? "文件内无有效非空行" : "";
                return new LocalDictStatus(defaultSummary, f, true, false, lines, err);
            } catch (Throwable t) {
                return new LocalDictStatus(defaultSummary, f, true, false,
                        Collections.emptyList(), "读取失败: " + t.getMessage());
            }
        }

        File resolved = resolveLocalTxtFile("");
        if (resolved == null) {
            return new LocalDictStatus(defaultSummary, null, false, false,
                    Collections.emptyList(), "未找到本地词库文件");
        }
        try {
            List<String> lines = readLinesFromFile(resolved);
            String err = lines.isEmpty() ? "词库文件为空" : "";
            return new LocalDictStatus(defaultSummary, resolved, false, false, lines, err);
        } catch (Throwable t) {
            return new LocalDictStatus(defaultSummary, resolved, false, false,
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
                sCurrentSourceDesc = "本地词库·" + txtFile.getName();
                sLastError = "";
            } else {
                sCachedSummary = "";
                sCurrentSourceDesc = "本地词库·" + txtFile.getName();
                sLastError = "词库文件为空";
            }
        } catch (Throwable t) {
            sCachedSummary = "";
            sLastError = "读取本地词库异常";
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
                return new ApiFetchResult(false, "", "HTTP 状态码 " + code);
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
                return new ApiFetchResult(false, "", "接口返回内容为空");
            }

            String extracted;
            if (!apiKey.isEmpty()) {
                Object json;
                if (response.startsWith("[")) {
                    json = new JSONArray(response);
                } else if (response.startsWith("{")) {
                    json = new JSONObject(response);
                } else {
                    return new ApiFetchResult(false, "", "返回内容不是有效 JSON");
                }
                Object val = findFirstValueByKey(json, apiKey);
                if (val == null || val == JSONObject.NULL) {
                    return new ApiFetchResult(false, "", "未找到 JSON 字段 \"" + apiKey + "\"");
                }
                extracted = val.toString().trim();
                if (extracted.isEmpty()) {
                    return new ApiFetchResult(false, "", "字段 \"" + apiKey + "\" 的值为空");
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
        builder.setSubTitle("发送图片或大表情时替换外显文字（上限 " + MAX_SUMMARY_LENGTH + " 字）");

        builder.addCustomView(createSectionLabel(activity, builder, "外显来源模式（三选一）", 0, 6));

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

        builder.addCustomView(buildModeTabs(activity, builder, selectedMode, () -> switchPanel.run()));

        buildFixedPanel(activity, builder, isNight, fixedPanel, getEffectiveFixedText(), etFixedRef);
        buildLocalPanel(activity, builder, isNight, localPanel, getEffectiveLocalPath(), etLocalRef, refreshLocalCardRef);
        buildApiPanel(activity, builder, isNight, apiPanel, getEffectiveApiUrl(), getEffectiveApiKey(),
                etApiUrlRef, etApiKeyRef, dialogRef);

        builder.addCustomView(fixedPanel);
        builder.addCustomView(localPanel);
        builder.addCustomView(apiPanel);

        switchPanel.run();

        builder.setNegativeButton("取消", null);
        builder.setPositiveButton("保存并生效", dialog -> {
            int mode = selectedMode[0];
            String fixedText = readTrimmed(etFixedRef[0]);
            String localPath = readTrimmed(etLocalRef[0]);
            String apiUrl = readTrimmed(etApiUrlRef[0]);
            String apiKey = readTrimmed(etApiKeyRef[0]);

            if (mode == MODE_FIXED) {
                if (fixedText.isEmpty()) {
                    ToastHelper.show(activity, "请输入要固定显示的外显文本");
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
                    ToastHelper.show(activity, "请输入以 http:// 或 https:// 开头的接口地址");
                    if (etApiUrlRef[0] != null) etApiUrlRef[0].requestFocus();
                    return;
                }
            }

            ConfigManager.setPicSummaryMode(modeToString(mode));
            ConfigManager.setPicSummaryFixedText(fixedText);
            ConfigManager.setPicSummaryLocalPath(localPath);
            ConfigManager.setPicSummaryApiUrl(apiUrl);
            ConfigManager.setPicSummaryKey(apiKey);

            // 同步更新旧版配置键以保持兼容
            ConfigManager.setPicSummaryUseLocal(mode == MODE_LOCAL);
            ConfigManager.setPicSummaryUrl(mode == MODE_LOCAL ? localPath : (mode == MODE_API ? apiUrl : fixedText));

            sLocalFileLastModified = -1L;
            sCurrentLocalFilePath = "";
            sLastError = "";
            sCachedSummary = "";

            dialog.dismiss();

            if (mode == MODE_API) {
                ToastHelper.show(activity, "已保存配置，正在获取接口内容...");
                fetchNextSummary(true, () -> {
                    if (!activity.isFinishing() && !activity.isDestroyed() && onSaved != null) {
                        onSaved.run();
                    }
                });
                if (onSaved != null) onSaved.run();
            } else if (mode == MODE_LOCAL) {
                fetchNextSummary(true, null);
                if (sCachedSummary == null || sCachedSummary.isEmpty()) {
                    ToastHelper.show(activity, "已保存本地词库模式，但暂未找到有效词库内容");
                } else {
                    ToastHelper.show(activity, "已保存图片外显配置（本地词库）");
                }
                if (onSaved != null) onSaved.run();
            } else {
                fetchNextSummary(true, null);
                ToastHelper.show(activity, "已保存图片外显配置（固定文本）");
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

        panel.addView(createIntroCard(activity, builder,
                "每次发送图片或大表情时，都会固定显示下方填写的文字。"));

        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 6f));

        TextView tvLabel = new TextView(activity);
        tvLabel.setText("固定外显文本");
        tvLabel.setTextSize(13f);
        tvLabel.getPaint().setFakeBoldText(true);
        tvLabel.setTextColor(builder.textColor);
        headerRow.addView(tvLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvCount = new TextView(activity);
        tvCount.setTextSize(12f);
        headerRow.addView(tvCount);
        panel.addView(headerRow);

        EditText etFixed = createStyledEditText(activity, builder, "请输入外显文字，例如：[动画表情]", initialText);
        panel.addView(etFixed);
        outInput[0] = etFixed;

        TextView tvUrlHint = new TextView(activity);
        tvUrlHint.setText("提示：检测到您输入了网址。若想从接口动态获取内容，请点击上方「网络 API」模式。");
        tvUrlHint.setTextSize(12f);
        tvUrlHint.setTextColor(isNight ? Color.parseColor("#E6A23C") : Color.parseColor("#D46B08"));
        tvUrlHint.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 6f));
        panel.addView(tvUrlHint);

        TextView tvPreview = new TextView(activity);
        tvPreview.setTextSize(12f);
        tvPreview.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 4f));
        panel.addView(tvPreview);

        Runnable updateMeta = () -> {
            String raw = readTrimmed(etFixed);
            int len = raw.length();
            if (len > MAX_SUMMARY_LENGTH) {
                tvCount.setText(len + " / " + MAX_SUMMARY_LENGTH + "（将截取前" + MAX_SUMMARY_LENGTH + "字）");
                tvCount.setTextColor(isNight ? Color.parseColor("#E6A23C") : Color.parseColor("#D46B08"));
            } else {
                tvCount.setText(len + " / " + MAX_SUMMARY_LENGTH);
                tvCount.setTextColor(builder.subTextColor);
            }

            tvUrlHint.setVisibility(isHttpUrl(raw) ? View.VISIBLE : View.GONE);

            if (raw.isEmpty()) {
                tvPreview.setText("预览：尚未填写文本，保存前请先输入内容");
                tvPreview.setTextColor(builder.subTextColor);
            } else {
                tvPreview.setText("实际发送外显：" + truncateSummary(raw));
                tvPreview.setTextColor(builder.greenColor);
            }
        };

        etFixed.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateMeta.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        updateMeta.run();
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

        panel.addView(createIntroCard(activity, builder,
                "每次发图时从本地 .txt 词库中随机抽取一行（文件内每行一条文本）。"));

        LinearLayout statusCard = new LinearLayout(activity);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = SettingDialogBuilder.dp2px(activity, 10f);
        statusCard.setLayoutParams(cardLp);
        panel.addView(statusCard);

        panel.addView(createSectionLabel(activity, builder, "自定义 .txt 文件路径（可选）", 0, 6));

        EditText etPath = createStyledEditText(activity, builder, "留空则自动读取 zzz/summary.txt", initialPath);
        panel.addView(etPath);
        outInput[0] = etPath;

        TextView tvHelp = new TextView(activity);
        tvHelp.setText("提示：留空时优先读取 zzz/summary.txt；若不存在则自动读取 zzz/ 下首个 .txt 文件。");
        tvHelp.setTextSize(11.5f);
        tvHelp.setTextColor(builder.subTextColor);
        tvHelp.setLineSpacing(SettingDialogBuilder.dp2px(activity, 2f), 1f);
        tvHelp.setPadding(SettingDialogBuilder.dp2px(activity, 2f), 0,
                SettingDialogBuilder.dp2px(activity, 2f), SettingDialogBuilder.dp2px(activity, 4f));
        panel.addView(tvHelp);

        Runnable refreshCard = () -> renderLocalStatusCard(activity, builder, isNight, statusCard, etPath, outRefresh);
        outRefresh[0] = refreshCard;

        etPath.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refreshCard.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        refreshCard.run();
    }

    private static void renderLocalStatusCard(
            Activity activity,
            SettingDialogBuilder builder,
            boolean isNight,
            LinearLayout card,
            EditText etPath,
            Runnable[] selfRefresh
    ) {
        card.removeAllViews();
        int padH = SettingDialogBuilder.dp2px(activity, 12f);
        int padV = SettingDialogBuilder.dp2px(activity, 10f);
        card.setPadding(padH, padV, padH, padV);

        String customPath = readTrimmed(etPath);
        LocalDictStatus status = inspectLocalDictionary(activity, customPath);

        if (status.isReady()) {
            applyCardStyle(activity, card,
                    isNight ? Color.parseColor("#162B1D") : Color.parseColor("#EEFBF1"),
                    isNight ? Color.parseColor("#2B5A38") : Color.parseColor("#B7EB8F"));

            TextView tvTitle = new TextView(activity);
            tvTitle.setText("✔ 已就绪：" + status.resolvedFile.getName() + "（共 " + status.lines.size() + " 条词库）");
            tvTitle.setTextSize(13f);
            tvTitle.getPaint().setFakeBoldText(true);
            tvTitle.setTextColor(isNight ? Color.parseColor("#73D13D") : Color.parseColor("#237804"));
            card.addView(tvTitle);

            String sample = truncateSummary(status.lines.get(sRandom.nextInt(status.lines.size())));
            TextView tvSample = new TextView(activity);
            tvSample.setText("随机示例：" + sample);
            tvSample.setTextSize(12f);
            tvSample.setTextColor(builder.textColor);
            tvSample.setPadding(0, SettingDialogBuilder.dp2px(activity, 4f), 0, 0);
            card.addView(tvSample);

            final String absPath = status.resolvedFile.getAbsolutePath();
            TextView tvPath = new TextView(activity);
            tvPath.setText("路径：" + absPath + "（点此复制）");
            tvPath.setTextSize(11.5f);
            tvPath.setTextColor(builder.subTextColor);
            tvPath.setPadding(0, SettingDialogBuilder.dp2px(activity, 3f), 0, 0);
            tvPath.setOnClickListener(v -> {
                UiUtils.copyToClipboard(activity, "pic_summary_path", absPath);
                ToastHelper.show(activity, "已复制词库路径");
            });
            card.addView(tvPath);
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
        tvDesc.setPadding(0, SettingDialogBuilder.dp2px(activity, 4f), 0, SettingDialogBuilder.dp2px(activity, 8f));

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        if (status.customPathInvalid) {
            tvTitle.setText("[注意] " + status.errorMessage);
            tvDesc.setText("当前填入的路径无法读取：" + customPath + "\n请填写存在的 .txt 文件路径，或清空改用默认目录。");

            btnRow.addView(createCompactButton(activity, builder, "清空改用默认", builder.accentColor, v -> {
                etPath.setText("");
            }), createWeightedButtonLp(activity, false));

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, true));
        } else if (status.resolvedFile != null) {
            // 文件存在但内容为空或读取异常
            tvTitle.setText("[注意] 词库文件暂无有效内容：" + status.resolvedFile.getName());
            tvDesc.setText(status.errorMessage + "\n路径：" + status.resolvedFile.getAbsolutePath());

            btnRow.addView(createCompactButton(activity, builder, "写入示例词库", builder.accentColor, v -> {
                if (writeSampleDictFile(activity, status.resolvedFile)) {
                    sLocalFileLastModified = -1L;
                    if (selfRefresh[0] != null) selfRefresh[0].run();
                }
            }), createWeightedButtonLp(activity, false));

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, true));
        } else {
            final String defaultPath = status.defaultSummaryFile != null
                    ? status.defaultSummaryFile.getAbsolutePath() : "zzz/summary.txt";
            tvTitle.setText("[注意] 未找到本地词库文件，此模式下功能暂不生效");
            tvDesc.setText("请将 .txt 文件放入以下路径（每行一条外显文本）：\n" + defaultPath);

            if (status.defaultSummaryFile != null) {
                btnRow.addView(createCompactButton(activity, builder, "生成示例词库", builder.accentColor, v -> {
                    if (writeSampleDictFile(activity, status.defaultSummaryFile)) {
                        sLocalFileLastModified = -1L;
                        if (selfRefresh[0] != null) selfRefresh[0].run();
                    }
                }), createWeightedButtonLp(activity, false));
            }

            btnRow.addView(createCompactButton(activity, builder, "复制路径", builder.textColor, v -> {
                UiUtils.copyToClipboard(activity, "pic_summary_default_path", defaultPath);
                ToastHelper.show(activity, "已复制默认路径");
            }), createWeightedButtonLp(activity, status.defaultSummaryFile != null));

            btnRow.addView(createCompactButton(activity, builder, "重新检测", builder.textColor, v -> {
                if (selfRefresh[0] != null) selfRefresh[0].run();
            }), createWeightedButtonLp(activity, true));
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
            ToastHelper.show(activity, "已写入示例词库：" + targetFile.getName());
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
            boolean isNight,
            LinearLayout panel,
            String initialUrl,
            String initialKey,
            EditText[] outUrl,
            EditText[] outKey,
            Dialog[] dialogRef
    ) {
        panel.setOrientation(LinearLayout.VERTICAL);

        panel.addView(createIntroCard(activity, builder,
                "每次发送图片后会自动请求一次 HTTP 接口，提前获取下一条外显文本。"));

        panel.addView(createSectionLabel(activity, builder, "接口地址 (URL)", 0, 6));
        EditText etUrl = createStyledEditText(activity, builder, "例如：https://v1.hitokoto.cn", initialUrl);
        panel.addView(etUrl);
        outUrl[0] = etUrl;

        panel.addView(createSectionLabel(activity, builder, "JSON 提取字段 Key（可选，支持嵌套查找）", 2, 6));
        EditText etKey = createStyledEditText(activity, builder, "纯文本接口留空；JSON 接口填字段名如 hitokoto", initialKey);
        panel.addView(etKey);
        outKey[0] = etKey;

        LinearLayout testCard = new LinearLayout(activity);
        testCard.setOrientation(LinearLayout.VERTICAL);
        int padH = SettingDialogBuilder.dp2px(activity, 12f);
        int padV = SettingDialogBuilder.dp2px(activity, 10f);
        testCard.setPadding(padH, padV, padH, padV);
        applyCardStyle(activity, testCard, builder.cardBgColor, builder.strokeColor);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = SettingDialogBuilder.dp2px(activity, 6f);
        testCard.setLayoutParams(cardLp);

        LinearLayout testRow = new LinearLayout(activity);
        testRow.setOrientation(LinearLayout.HORIZONTAL);
        testRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTestTitle = new TextView(activity);
        tvTestTitle.setText("接口连通性测试");
        tvTestTitle.setTextSize(12.5f);
        tvTestTitle.getPaint().setFakeBoldText(true);
        tvTestTitle.setTextColor(builder.textColor);
        testRow.addView(tvTestTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnTest = new TextView(activity);
        btnTest.setText("测试获取");
        btnTest.setTextSize(12f);
        btnTest.setTextColor(Color.WHITE);
        btnTest.getPaint().setFakeBoldText(true);
        btnTest.setGravity(Gravity.CENTER);
        btnTest.setPadding(SettingDialogBuilder.dp2px(activity, 12f), SettingDialogBuilder.dp2px(activity, 6f),
                SettingDialogBuilder.dp2px(activity, 12f), SettingDialogBuilder.dp2px(activity, 6f));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(builder.accentColor);
        btnBg.setCornerRadius(SettingDialogBuilder.dp2px(activity, 8f));
        btnTest.setBackground(btnBg);
        testRow.addView(btnTest);
        testCard.addView(testRow);

        TextView tvResult = new TextView(activity);
        tvResult.setText("点击「测试获取」可预览接口返回的外显文字");
        tvResult.setTextSize(12f);
        tvResult.setTextColor(builder.subTextColor);
        tvResult.setLineSpacing(SettingDialogBuilder.dp2px(activity, 2f), 1f);
        tvResult.setPadding(0, SettingDialogBuilder.dp2px(activity, 6f), 0, 0);
        testCard.addView(tvResult);

        final AtomicInteger testSeq = new AtomicInteger(0);
        btnTest.setOnClickListener(v -> {
            String url = readTrimmed(etUrl);
            String key = readTrimmed(etKey);
            if (url.isEmpty() || !isHttpUrl(url)) {
                tvResult.setText("请先输入以 http:// 或 https:// 开头的接口地址");
                tvResult.setTextColor(builder.dangerColor);
                return;
            }

            final int seq = testSeq.incrementAndGet();
            btnTest.setEnabled(false);
            btnTest.setAlpha(0.6f);
            tvResult.setText("正在请求接口...");
            tvResult.setTextColor(builder.subTextColor);

            sNetWorker.execute(() -> {
                ApiFetchResult res = requestApiSummary(url, key);
                sMainHandler.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (dialogRef[0] != null && !dialogRef[0].isShowing()) return;
                    if (seq != testSeq.get()) return;

                    btnTest.setEnabled(true);
                    btnTest.setAlpha(1.0f);
                    if (res.success) {
                        tvResult.setText("✔ 获取成功（" + res.summary.length() + "字）：" + res.summary);
                        tvResult.setTextColor(isNight ? Color.parseColor("#73D13D") : Color.parseColor("#237804"));
                    } else {
                        tvResult.setText("获取失败：" + res.errorMessage);
                        tvResult.setTextColor(builder.dangerColor);
                    }
                });
            });
        });

        panel.addView(testCard);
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

    private static View createIntroCard(Activity activity, SettingDialogBuilder builder, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.setTextColor(builder.subTextColor);
        tv.setLineSpacing(SettingDialogBuilder.dp2px(activity, 2f), 1f);
        tv.setPadding(
                SettingDialogBuilder.dp2px(activity, 10f),
                SettingDialogBuilder.dp2px(activity, 8f),
                SettingDialogBuilder.dp2px(activity, 10f),
                SettingDialogBuilder.dp2px(activity, 8f)
        );

        GradientDrawable gd = new GradientDrawable();
        gd.setColor(builder.cardBgColor);
        gd.setCornerRadius(SettingDialogBuilder.dp2px(activity, 9f));
        tv.setBackground(gd);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = SettingDialogBuilder.dp2px(activity, 10f);
        tv.setLayoutParams(lp);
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
