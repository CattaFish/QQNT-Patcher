package com.tencent.qqnt.patch.uiengine.theme;

import android.content.Context;
import android.graphics.Color;

import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;
import com.tencent.qqnt.patch.util.ThemeHelper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 主题管理器：内置 3 套差异化液态玻璃预设 + 外部 /zzz/themes/<name>/ 独立热加载与示例包生成
 */
public final class ThemeManager {

    private static final String TAG = "ThemeManager";
    private static final String KEY_ACTIVE_THEME = "zzz_custom_ui_theme_id";
    private static final String KEY_APPEARANCE_MODE = "zzz_custom_ui_appearance_mode";

    public static final String MODE_FOLLOW_QQ = "follow";
    public static final String MODE_FORCE_LIGHT = "light";
    public static final String MODE_FORCE_DARK = "dark";

    public static final String BUILTIN_GLACIER = "builtin_glacier";
    public static final String BUILTIN_SAKURA = "builtin_sakura";
    public static final String BUILTIN_NIGHTFALL = "builtin_nightfall";
    private static final String EXTERNAL_PREFIX = "ext:";

    private static final AtomicInteger sThemeVersion = new AtomicInteger(1);
    private static volatile String sLastLoadError = "";

    private ThemeManager() {}

    public static final class ThemeOption {
        public final String id;
        public final String name;
        public final String desc;
        public final boolean isExternal;

        public ThemeOption(String id, String name, String desc, boolean isExternal) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.isExternal = isExternal;
        }
    }

    public static int getVersion() {
        return sThemeVersion.get();
    }

    public static String getLastLoadError() {
        return sLastLoadError;
    }

    public static void notifyChanged() {
        sThemeVersion.incrementAndGet();
        ThemeBackdropCache.clear();
        ThemeAssetResolver.clearIconCache();
    }

    public static String getSelectedThemeId() {
        String id = ConfigManager.getString(KEY_ACTIVE_THEME, BUILTIN_GLACIER);
        return (id == null || id.trim().isEmpty()) ? BUILTIN_GLACIER : id.trim();
    }

    public static void setSelectedThemeId(String themeId) {
        String target = (themeId == null || themeId.trim().isEmpty()) ? BUILTIN_GLACIER : themeId.trim();
        ConfigManager.setString(KEY_ACTIVE_THEME, target);
        notifyChanged();
    }

    public static String getAppearanceMode() {
        String mode = ConfigManager.getString(KEY_APPEARANCE_MODE, MODE_FOLLOW_QQ);
        if (MODE_FORCE_LIGHT.equals(mode) || MODE_FORCE_DARK.equals(mode)) {
            return mode;
        }
        return MODE_FOLLOW_QQ;
    }

    public static void setAppearanceMode(String mode) {
        String target = (MODE_FORCE_LIGHT.equals(mode) || MODE_FORCE_DARK.equals(mode))
                ? mode
                : MODE_FOLLOW_QQ;
        ConfigManager.setString(KEY_APPEARANCE_MODE, target);
        notifyChanged();
    }

    public static boolean isEffectiveNightMode() {
        String mode = getAppearanceMode();
        if (MODE_FORCE_DARK.equals(mode)) return true;
        if (MODE_FORCE_LIGHT.equals(mode)) return false;
        return isNightModeSafe();
    }

    public static File getThemesRootDir(Context context, boolean autoCreate) {
        return StorageHelper.getZzzSubDir(context, "themes", autoCreate);
    }

    public static List<ThemeOption> listBuiltinThemes() {
        List<ThemeOption> list = new ArrayList<>();
        list.add(new ThemeOption(BUILTIN_GLACIER, "冰川蓝", "中性清透液态玻璃，自适应日夜模式", false));
        list.add(new ThemeOption(BUILTIN_SAKURA, "樱落粉", "樱粉柔雾液态玻璃与暖粉流光按钮", false));
        list.add(new ThemeOption(BUILTIN_NIGHTFALL, "星夜紫", "深邃雾紫液态玻璃，沉浸暗夜风格", false));
        return list;
    }

    public static List<ThemeOption> listExternalThemes(Context context) {
        List<ThemeOption> list = new ArrayList<>();
        File root = getThemesRootDir(context, false);
        if (root == null || !root.exists() || !root.isDirectory()) {
            return list;
        }
        File[] dirs = root.listFiles();
        if (dirs == null) {
            return list;
        }
        Arrays.sort(dirs, Comparator.comparing(File::getName));
        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory() || dir.getName().startsWith(".")) continue;
            String folderName = dir.getName();
            File jsonFile = new File(dir, "theme.json");
            ThemeAssetResolver probe = ThemeAssetResolver.forExternal(EXTERNAL_PREFIX + folderName, dir, false);
            boolean hasBg = probe.hasAnyCustomBackground();
            boolean hasIcon = probe.hasAnyCustomIcon();
            if (!jsonFile.exists() && !hasBg && !hasIcon) {
                continue;
            }
            String displayName = folderName;
            String desc = buildAutoDesc(hasBg, hasIcon);
            if (jsonFile.isFile()) {
                JSONObject obj = readJsonSafe(jsonFile, false);
                if (obj != null) {
                    String n = obj.optString("name", "").trim();
                    String d = obj.optString("description", "").trim();
                    if (!n.isEmpty()) displayName = n;
                    if (!d.isEmpty()) desc = d;
                } else {
                    desc = "theme.json 解析失败，请检查语法";
                }
            }
            list.add(new ThemeOption(EXTERNAL_PREFIX + folderName, displayName, desc, true));
        }
        return list;
    }

    public static List<ThemeOption> listAvailableThemes(Context context) {
        List<ThemeOption> list = listBuiltinThemes();
        list.addAll(listExternalThemes(context));
        return list;
    }

    private static String buildAutoDesc(boolean hasBg, boolean hasIcon) {
        if (hasBg && hasIcon) return "自定义背景 + 自定义图标";
        if (hasBg) return "自定义背景图";
        if (hasIcon) return "自定义图标";
        return "自定义配色";
    }

    public static String getCurrentThemeName(Context context) {
        String id = getSelectedThemeId();
        for (ThemeOption opt : listAvailableThemes(context)) {
            if (opt.id.equals(id)) {
                return (opt.isExternal ? "自定义 · " : "默认 · ") + opt.name;
            }
        }
        return "默认 · 冰川蓝";
    }

    public static UiTheme loadActiveTheme(Context context) {
        return loadActiveThemeForMode(context, isEffectiveNightMode());
    }

    public static UiTheme loadActiveThemeForMode(Context context, boolean isNight) {
        sLastLoadError = "";
        String id = getSelectedThemeId();

        if (id.startsWith(EXTERNAL_PREFIX)) {
            String dirName = id.substring(EXTERNAL_PREFIX.length()).trim();
            File root = getThemesRootDir(context, false);
            if (root != null && isSafeDirName(dirName)) {
                File themeDir = new File(root, dirName);
                if (themeDir.exists() && themeDir.isDirectory()) {
                    UiTheme ext = loadExternalTheme(themeDir, dirName, isNight);
                    if (ext != null) return ext;
                } else {
                    sLastLoadError = "未找到自定义主题目录: " + dirName;
                }
            } else {
                sLastLoadError = "自定义主题目录名无效";
            }
            return buildBuiltinTheme(BUILTIN_GLACIER, isNight);
        }
        return buildBuiltinTheme(id, isNight);
    }

    private static boolean isSafeDirName(String name) {
        return name != null && !name.isEmpty()
                && !".".equals(name) && !"..".equals(name)
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0;
    }

    public static boolean createSampleTheme(Context context) {
        try {
            File root = getThemesRootDir(context, true);
            File sampleDir = new File(root, "示例主题");
            File iconsDir = new File(sampleDir, "icons");
            if (!iconsDir.exists() && !iconsDir.mkdirs()) {
                return false;
            }
            File jsonFile = new File(sampleDir, "theme.json");
            String template = "{\n"
                    + "  \"version\": 1,\n"
                    + "  \"name\": \"示例液态玻璃主题\",\n"
                    + "  \"description\": \"自定义液态玻璃主题示例\",\n"
                    + "  \"glass_blur_radius\": 5,\n"
                    + "  \"glass_saturation\": 1.6,\n"
                    + "  \"card_radius_dp\": 22,\n"
                    + "  \"input_radius_dp\": 16,\n"
                    + "  \"action_btn_size_dp\": 64,\n"
                    + "  \"tint_custom_icons\": false,\n"
                    + "  \"day\": {\n"
                    + "    \"bg_top\": \"#CFE4FF\",\n"
                    + "    \"bg_mid\": \"#EAF2FF\",\n"
                    + "    \"bg_bottom\": \"#F8FBFF\",\n"
                    + "    \"scrim_top\": \"#08FFFFFF\",\n"
                    + "    \"scrim_bottom\": \"#52EDF4FF\",\n"
                    + "    \"glass_tint\": \"#48FFFFFF\",\n"
                    + "    \"sheet_tint\": \"#48FFFFFF\",\n"
                    + "    \"glass_edge\": \"#78FFFFFF\",\n"
                    + "    \"glass_specular\": \"#9CFFFFFF\",\n"
                    + "    \"input_bg\": \"#6EEFF6FF\",\n"
                    + "    \"input_stroke\": \"#78FFFFFF\",\n"
                    + "    \"divider_color\": \"#2A182234\",\n"
                    + "    \"danger_color\": \"#FFFF453A\",\n"
                    + "    \"primary_start\": \"#6652A4FF\",\n"
                    + "    \"primary_end\": \"#667E8EFF\",\n"
                    + "    \"primary_stroke\": \"#CCFFFFFF\",\n"
                    + "    \"primary_icon\": \"#FFFFFFFF\",\n"
                    + "    \"text_primary\": \"#FF182438\",\n"
                    + "    \"text_secondary\": \"#FF2B3E59\",\n"
                    + "    \"text_hint\": \"#FF5C7294\",\n"
                    + "    \"accent_text\": \"#FF408CFF\",\n"
                    + "    \"link_text\": \"#FF408CFF\",\n"
                    + "    \"bottom_icon\": \"#FF1E304A\",\n"
                    + "    \"bottom_label\": \"#FF182942\",\n"
                    + "    \"text_shadow\": \"#B8FFFFFF\"\n"
                    + "  },\n"
                    + "  \"night\": {\n"
                    + "    \"bg_top\": \"#18233A\",\n"
                    + "    \"bg_mid\": \"#1E2C47\",\n"
                    + "    \"bg_bottom\": \"#121A2C\",\n"
                    + "    \"scrim_top\": \"#0D0D172B\",\n"
                    + "    \"scrim_bottom\": \"#6E0F182B\",\n"
                    + "    \"glass_tint\": \"#52141418\",\n"
                    + "    \"sheet_tint\": \"#52141418\",\n"
                    + "    \"glass_edge\": \"#2EFFFFFF\",\n"
                    + "    \"glass_specular\": \"#4DFFFFFF\",\n"
                    + "    \"input_bg\": \"#47131D30\",\n"
                    + "    \"input_stroke\": \"#38FFFFFF\",\n"
                    + "    \"divider_color\": \"#44FFFFFF\",\n"
                    + "    \"danger_color\": \"#FFFF453A\",\n"
                    + "    \"primary_start\": \"#5858B2FF\",\n"
                    + "    \"primary_end\": \"#588C82FF\",\n"
                    + "    \"primary_stroke\": \"#88FFFFFF\",\n"
                    + "    \"primary_icon\": \"#FFFFFFFF\",\n"
                    + "    \"text_primary\": \"#FFF6FAFF\",\n"
                    + "    \"text_secondary\": \"#FFE2ECFA\",\n"
                    + "    \"text_hint\": \"#FFC2D1E8\",\n"
                    + "    \"accent_text\": \"#FFA6D8FF\",\n"
                    + "    \"link_text\": \"#FFA6D8FF\",\n"
                    + "    \"bottom_icon\": \"#F5FFFFFF\",\n"
                    + "    \"bottom_label\": \"#F5FFFFFF\",\n"
                    + "    \"text_shadow\": \"#B0000000\"\n"
                    + "  }\n"
                    + "}\n";
            try (FileOutputStream fos = new FileOutputStream(jsonFile, false);
                 OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                osw.write(template);
                osw.flush();
            }
            return true;
        } catch (Throwable t) {
            PLog.e(TAG, "生成示例主题失败", t);
            return false;
        }
    }

    private static UiTheme buildBuiltinTheme(String id, boolean isNight) {
        String resolvedId = (BUILTIN_SAKURA.equals(id) || BUILTIN_NIGHTFALL.equals(id))
                ? id : BUILTIN_GLACIER;
        ThemeAssetResolver resolver = ThemeAssetResolver.forBuiltin(resolvedId, isNight);

        if (BUILTIN_SAKURA.equals(resolvedId)) {
            UiTheme.Builder b = UiTheme.builder(BUILTIN_SAKURA, "樱落粉", isNight)
                    .description("樱粉柔雾液态玻璃")
                    .assets(resolver);
            if (isNight) {
                b.bgColors(Color.parseColor("#24172B"), Color.parseColor("#1B1424"), Color.parseColor("#110E18"))
                        .scrimColors(Color.parseColor("#14120D1A"), Color.parseColor("#78110E18"))
                        .glassStyle(Color.argb(92, 42, 22, 36), Color.argb(66, 255, 210, 232), Color.argb(96, 255, 226, 240), 5, 1.65f)
                        .inputColors(Color.parseColor("#54301E36"), Color.parseColor("#42FFD6E8"))
                        .primaryColors(Color.parseColor("#70FF6EA6"), Color.parseColor("#70B07CFF"), Color.parseColor("#99FFE2F0"), Color.WHITE)
                        .textColors(Color.parseColor("#FFFFF5F9"), Color.parseColor("#FFE8D0E6"), Color.parseColor("#FFC7AEC9"), Color.parseColor("#FFFF9EC9"))
                        .bottomColors(Color.parseColor("#F5FFF5FA"), Color.parseColor("#F5FFF5FA"), Color.parseColor("#B0000000"));
            } else {
                b.bgColors(Color.parseColor("#FFE4F0"), Color.parseColor("#F9F1FF"), Color.parseColor("#FFFFFF"))
                        .scrimColors(Color.parseColor("#0AFFFFFF"), Color.parseColor("#54FFF5F9"))
                        .glassStyle(Color.argb(46, 255, 236, 244), Color.argb(105, 255, 230, 242), Color.argb(150, 255, 255, 255), 5, 1.65f)
                        .inputColors(Color.parseColor("#6BFFF2F7"), Color.parseColor("#88FFE0EE"))
                        .primaryColors(Color.parseColor("#6BFF6EA6"), Color.parseColor("#6BFF9A8B"), Color.parseColor("#CCFFFFFF"), Color.WHITE)
                        .textColors(Color.parseColor("#FF2A1D2B"), Color.parseColor("#FF5E485E"), Color.parseColor("#FF8A7289"), Color.parseColor("#FFE6538E"))
                        .bottomColors(Color.parseColor("#FF3B243B"), Color.parseColor("#FF2E1B2E"), Color.parseColor("#B8FFFFFF"));
            }
            return b.build();
        }

        if (BUILTIN_NIGHTFALL.equals(resolvedId)) {
            return UiTheme.builder(BUILTIN_NIGHTFALL, "星夜紫", true)
                    .description("深邃雾紫液态玻璃")
                    .assets(ThemeAssetResolver.forBuiltin(BUILTIN_NIGHTFALL, true))
                    .bgColors(Color.parseColor("#1A1733"), Color.parseColor("#141326"), Color.parseColor("#0C0D18"))
                    .scrimColors(Color.parseColor("#160C0D18"), Color.parseColor("#820C0D18"))
                    .glassStyle(Color.argb(96, 24, 22, 46), Color.argb(66, 196, 198, 255), Color.argb(96, 222, 224, 255), 6, 1.65f)
                    .inputColors(Color.parseColor("#54212040"), Color.parseColor("#40C4C6FF"))
                    .primaryColors(Color.parseColor("#707B78FF"), Color.parseColor("#7058B8FF"), Color.parseColor("#99D4D6FF"), Color.WHITE)
                    .textColors(Color.parseColor("#FFF2F3FF"), Color.parseColor("#FFC8CCF0"), Color.parseColor("#FFA0A5CE"), Color.parseColor("#FFAAB0FF"))
                    .bottomColors(Color.parseColor("#F5F2F3FF"), Color.parseColor("#F5F2F3FF"), Color.parseColor("#B8000000"))
                    .build();
        }

        return UiTheme.builder(BUILTIN_GLACIER, "冰川蓝", isNight)
                .description("中性清透液态玻璃")
                .assets(resolver)
                .build();
    }

    private static UiTheme loadExternalTheme(File themeDir, String dirName, boolean requestedNight) {
        try {
            String fullId = EXTERNAL_PREFIX + dirName;
            File jsonFile = new File(themeDir, "theme.json");
            JSONObject root = jsonFile.isFile() ? readJsonSafe(jsonFile, true) : null;
            boolean effectiveNight = resolveEffectiveExternalNight(root, requestedNight);

            String name = (root != null && !root.optString("name", "").trim().isEmpty())
                    ? root.optString("name").trim()
                    : dirName;
            String desc = root != null ? root.optString("description", "") : "";

            UiTheme.Builder b = UiTheme.builder(fullId, name, effectiveNight)
                    .description(desc)
                    .external(true)
                    .assets(ThemeAssetResolver.forExternal(fullId, themeDir, effectiveNight));

            if (root != null) {
                int blur = clampInt(root.optInt("glass_blur_radius", 5), 0, 14);
                float sat = clampFloat((float) root.optDouble("glass_saturation", 1.60), 0.5f, 2.5f);
                float cardR = clampFloat((float) root.optDouble("card_radius_dp", 22.0), 8f, 36f);
                float inputR = clampFloat((float) root.optDouble("input_radius_dp", 16.0), 6f, 28f);
                float btnSize = clampFloat((float) root.optDouble("action_btn_size_dp", 64.0), 52f, 78f);
                b.radii(cardR, inputR, btnSize);
                b.tintCustomIcons(root.optBoolean("tint_custom_icons", false));

                JSONObject palette = root.optJSONObject(effectiveNight ? "night" : "day");
                if (palette == null) {
                    palette = root.optJSONObject(effectiveNight ? "day" : "night");
                }
                List<String> badKeys = new ArrayList<>();
                applyJsonPalette(b, palette, effectiveNight, blur, sat, badKeys);
                if (!badKeys.isEmpty()) {
                    sLastLoadError = "无效色值字段: " + joinKeys(badKeys);
                }
            }
            return b.build();
        } catch (Throwable t) {
            sLastLoadError = "加载失败: " + t.getMessage();
            PLog.w(TAG, "加载外部主题 [" + dirName + "] 失败，回退默认主题: " + t.getMessage());
            return null;
        }
    }

    private static boolean resolveEffectiveExternalNight(JSONObject root, boolean fallbackNight) {
        if (root != null) {
            String forceMode = root.optString("force_mode", "").trim().toLowerCase(Locale.ROOT);
            if ("dark".equals(forceMode) || "night".equals(forceMode)) {
                return true;
            }
            if ("light".equals(forceMode) || "day".equals(forceMode)) {
                return false;
            }
            boolean hasDay = root.optJSONObject("day") != null;
            boolean hasNight = root.optJSONObject("night") != null;
            if (!hasDay && hasNight) return true;
            if (hasDay && !hasNight) return false;
        }
        return fallbackNight;
    }

    private static void applyJsonPalette(
            UiTheme.Builder b, JSONObject p, boolean isNight, int rootBlur, float rootSat, List<String> badKeys) {
        UiTheme def = UiTheme.builder("tmp", "tmp", isNight).build();
        if (p == null) {
            b.glassStyle(def.glassTintColor, def.glassEdgeColor, def.glassSpecularColor, rootBlur, rootSat);
            return;
        }

        b.bgColors(
                parseColorChecked(p, "bg_top", def.bgTopColor, badKeys),
                parseColorChecked(p, "bg_mid", def.bgMidColor, badKeys),
                parseColorChecked(p, "bg_bottom", def.bgBottomColor, badKeys)
        );
        b.scrimColors(
                parseColorChecked(p, "scrim_top", def.scrimTopColor, badKeys),
                parseColorChecked(p, "scrim_bottom", def.scrimBottomColor, badKeys)
        );

        String tintKey = hasNonEmpty(p, "glass_tint") ? "glass_tint" : "card_bg";
        String edgeKey = hasNonEmpty(p, "glass_edge") ? "glass_edge" : "card_stroke";
        int gTint = parseColorChecked(p, tintKey, def.glassTintColor, badKeys);
        int gEdge = parseColorChecked(p, edgeKey, def.glassEdgeColor, badKeys);
        int gSpec = parseColorChecked(p, "glass_specular", def.glassSpecularColor, badKeys);
        int blur = clampInt(p.optInt("glass_blur_radius", rootBlur), 0, 14);
        float sat = clampFloat((float) p.optDouble("glass_saturation", rootSat), 0.5f, 2.5f);
        b.glassStyle(gTint, gEdge, gSpec, blur, sat);

        if (hasNonEmpty(p, "sheet_tint")) {
            b.sheetTintColor(parseColorChecked(p, "sheet_tint", gTint, badKeys));
        }

        b.inputColors(
                parseColorChecked(p, "input_bg", def.inputBgColor, badKeys),
                parseColorChecked(p, "input_stroke", def.inputStrokeColor, badKeys)
        );
        b.dividerColor(parseColorChecked(p, "divider_color", def.dividerColor, badKeys));
        b.dangerColor(parseColorChecked(p, "danger_color", def.dangerColor, badKeys));

        b.primaryColors(
                parseColorChecked(p, "primary_start", def.primaryStartColor, badKeys),
                parseColorChecked(p, "primary_end", def.primaryEndColor, badKeys),
                parseColorChecked(p, "primary_stroke", def.primaryStrokeColor, badKeys),
                parseColorChecked(p, "primary_icon", def.primaryIconColor, badKeys)
        );

        int accent = parseColorChecked(p, "accent_text", def.accentTextColor, badKeys);
        b.textColors(
                parseColorChecked(p, "text_primary", def.textPrimary, badKeys),
                parseColorChecked(p, "text_secondary", def.textSecondary, badKeys),
                parseColorChecked(p, "text_hint", def.textHint, badKeys),
                accent
        );
        if (hasNonEmpty(p, "link_text")) {
            b.linkTextColor(parseColorChecked(p, "link_text", accent, badKeys));
        }

        b.bottomColors(
                parseColorChecked(p, "bottom_icon", def.bottomIconColor, badKeys),
                parseColorChecked(p, "bottom_label", def.bottomLabelColor, badKeys),
                parseColorChecked(p, "text_shadow", def.textShadowColor, badKeys)
        );
    }

    private static boolean hasNonEmpty(JSONObject obj, String key) {
        return obj.has(key) && !obj.optString(key, "").trim().isEmpty();
    }

    private static int parseColorChecked(JSONObject p, String key, int fallback, List<String> badKeys) {
        if (p == null || !p.has(key)) return fallback;
        String raw = p.optString(key, "").trim();
        if (raw.isEmpty()) return fallback;
        try {
            return Color.parseColor(raw);
        } catch (Throwable ignored) {
            if (badKeys != null && !badKeys.contains(key)) {
                badKeys.add(key);
            }
            PLog.w(TAG, "theme.json 颜色值无效 [" + key + "] = \"" + raw + "\"");
            return fallback;
        }
    }

    private static String joinKeys(List<String> keys) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(keys.size(), 3);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(", ");
            sb.append(keys.get(i));
        }
        if (keys.size() > limit) sb.append(" 等");
        return sb.toString();
    }

    private static JSONObject readJsonSafe(File f, boolean recordError) {
        if (f == null || !f.isFile()) return null;
        if (f.length() == 0 || f.length() > 512 * 1024) {
            if (recordError) sLastLoadError = "theme.json 文件为空或超过 512KB";
            PLog.w(TAG, "theme.json 大小异常: " + f.getAbsolutePath() + " (" + f.length() + ")");
            return null;
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            String raw = sb.toString().trim();
            if (raw.startsWith("\uFEFF")) raw = raw.substring(1).trim();
            return new JSONObject(raw);
        } catch (Throwable t) {
            String msg = "theme.json 解析失败: " + t.getMessage();
            if (recordError) sLastLoadError = msg;
            PLog.w(TAG, msg + " [" + f.getAbsolutePath() + "]");
            return null;
        }
    }

    private static boolean isNightModeSafe() {
        try {
            return ThemeHelper.isNightMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int clampInt(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static float clampFloat(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}