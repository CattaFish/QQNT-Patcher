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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 主题管理器：内置 3 套差异化液态玻璃预设 + 外部 /zzz/themes/<name>/ 热加载与示例包生成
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

    public static List<ThemeOption> listAvailableThemes(Context context) {
        List<ThemeOption> list = new ArrayList<>();
        list.add(new ThemeOption(BUILTIN_GLACIER, "冰川蓝 (内置)", "中性清透液态玻璃，自适应日夜模式", false));
        list.add(new ThemeOption(BUILTIN_SAKURA, "樱落粉 (内置)", "樱粉柔雾液态玻璃与暖粉流光按钮", false));
        list.add(new ThemeOption(BUILTIN_NIGHTFALL, "星夜紫 (内置)", "深邃雾紫液态玻璃，沉浸暗夜风格", false));

        File root = getThemesRootDir(context, false);
        if (root != null && root.exists() && root.isDirectory()) {
            File[] dirs = root.listFiles();
            if (dirs != null) {
                Arrays.sort(dirs, Comparator.comparing(File::getName));
                for (File dir : dirs) {
                    if (dir == null || !dir.isDirectory() || dir.getName().startsWith(".")) continue;
                    String folderName = dir.getName();
                    File jsonFile = new File(dir, "theme.json");
                    ThemeAssetResolver probe = new ThemeAssetResolver(EXTERNAL_PREFIX + folderName, dir, false);
                    boolean hasBg = probe.hasAnyCustomBackground();
                    boolean hasIcon = probe.hasAnyCustomIcon();
                    if (!jsonFile.exists() && !hasBg && !hasIcon) {
                        continue;
                    }
                    String displayName = folderName;
                    String desc = buildAutoDesc(hasBg, hasIcon);
                    if (jsonFile.isFile()) {
                        JSONObject obj = readJsonSafe(jsonFile);
                        if (obj != null) {
                            String n = obj.optString("name", "").trim();
                            String d = obj.optString("description", "").trim();
                            if (!n.isEmpty()) displayName = n;
                            if (!d.isEmpty()) desc = d;
                        }
                    }
                    list.add(new ThemeOption(EXTERNAL_PREFIX + folderName, displayName + " (外部)", desc, true));
                }
            }
        }
        return list;
    }

    private static String buildAutoDesc(boolean hasBg, boolean hasIcon) {
        if (hasBg && hasIcon) return "外部主题包 (自定义背景 + 自定义图标)";
        if (hasBg) return "外部主题包 (自定义背景图)";
        if (hasIcon) return "外部主题包 (自定义图标)";
        return "外部主题包 (自定义配色)";
    }

    public static String getCurrentThemeName(Context context) {
        String id = getSelectedThemeId();
        for (ThemeOption opt : listAvailableThemes(context)) {
            if (opt.id.equals(id)) return opt.name;
        }
        return "冰川蓝 (内置)";
    }

    public static UiTheme loadActiveTheme(Context context) {
        return loadActiveThemeForMode(context, isEffectiveNightMode());
    }

    public static UiTheme loadActiveThemeForMode(Context context, boolean isNight) {
        String id = getSelectedThemeId();

        if (id.startsWith(EXTERNAL_PREFIX)) {
            String dirName = id.substring(EXTERNAL_PREFIX.length());
            File themeDir = new File(getThemesRootDir(context, false), dirName);
            if (themeDir.exists() && themeDir.isDirectory()) {
                UiTheme ext = loadExternalTheme(themeDir, dirName, isNight);
                if (ext != null) return ext;
            }
        }
        return buildBuiltinTheme(id, isNight);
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
                    + "  \"description\": \"支持 bg_login_portrait/landscape.jpg 与 icons/ic_back,ic_login_go,ic_phone,ic_register,ic_zzz.png\",\n"
                    + "  \"glass_blur_radius\": 5,\n"
                    + "  \"glass_saturation\": 1.6,\n"
                    + "  \"card_radius_dp\": 22,\n"
                    + "  \"input_radius_dp\": 16,\n"
                    + "  \"action_btn_size_dp\": 64,\n"
                    + "  \"tint_custom_icons\": false,\n"
                    + "  \"day\": {\n"
                    + "    \"glass_tint\": \"#24FFFFFF\",\n"
                    + "    \"glass_edge\": \"#5AFFFFFF\",\n"
                    + "    \"glass_specular\": \"#8CFFFFFF\",\n"
                    + "    \"input_bg\": \"#6EEFF6FF\",\n"
                    + "    \"input_stroke\": \"#78FFFFFF\",\n"
                    + "    \"primary_start\": \"#6652A4FF\",\n"
                    + "    \"primary_end\": \"#667E8EFF\",\n"
                    + "    \"accent_text\": \"#FF246CE8\"\n"
                    + "  },\n"
                    + "  \"night\": {\n"
                    + "    \"glass_tint\": \"#52141418\",\n"
                    + "    \"glass_edge\": \"#2EFFFFFF\",\n"
                    + "    \"glass_specular\": \"#4DFFFFFF\",\n"
                    + "    \"input_bg\": \"#47131D30\",\n"
                    + "    \"input_stroke\": \"#38FFFFFF\",\n"
                    + "    \"primary_start\": \"#5858B2FF\",\n"
                    + "    \"primary_end\": \"#588C82FF\",\n"
                    + "    \"accent_text\": \"#FFA6D8FF\"\n"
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
        ThemeAssetResolver resolver = new ThemeAssetResolver(id, null, isNight);

        if (BUILTIN_SAKURA.equals(id)) {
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

        if (BUILTIN_NIGHTFALL.equals(id)) {
            return UiTheme.builder(BUILTIN_NIGHTFALL, "星夜紫", true)
                    .description("深邃雾紫液态玻璃")
                    .assets(new ThemeAssetResolver(id, null, true))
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

    private static UiTheme loadExternalTheme(File themeDir, String dirName, boolean isNight) {
        try {
            String fullId = EXTERNAL_PREFIX + dirName;
            JSONObject root = readJsonSafe(new File(themeDir, "theme.json"));
            String name = (root != null && !root.optString("name", "").trim().isEmpty())
                    ? root.optString("name").trim()
                    : dirName;
            String desc = root != null ? root.optString("description", "") : "";

            UiTheme.Builder b = UiTheme.builder(fullId, name, isNight)
                    .description(desc)
                    .external(true)
                    .assets(new ThemeAssetResolver(fullId, themeDir, isNight));

            if (root != null) {
                int blur = clampInt(root.optInt("glass_blur_radius", 5), 0, 14);
                float sat = clampFloat((float) root.optDouble("glass_saturation", 1.60), 0.5f, 2.5f);
                float cardR = clampFloat((float) root.optDouble("card_radius_dp", 22.0), 8f, 36f);
                float inputR = clampFloat((float) root.optDouble("input_radius_dp", 16.0), 6f, 28f);
                float btnSize = clampFloat((float) root.optDouble("action_btn_size_dp", 64.0), 52f, 78f);
                b.radii(cardR, inputR, btnSize);
                b.tintCustomIcons(root.optBoolean("tint_custom_icons", false));

                JSONObject palette = root.optJSONObject(isNight ? "night" : "day");
                if (palette == null) {
                    palette = root.optJSONObject(isNight ? "day" : "night");
                }
                applyJsonPalette(b, palette, isNight, blur, sat);
            }
            return b.build();
        } catch (Throwable t) {
            PLog.w(TAG, "加载外部主题 [" + dirName + "] 失败，回退默认主题: " + t.getMessage());
            return null;
        }
    }

    private static void applyJsonPalette(UiTheme.Builder b, JSONObject p, boolean isNight, int rootBlur, float rootSat) {
        UiTheme def = UiTheme.builder("tmp", "tmp", isNight).build();
        if (p == null) {
            b.glassStyle(def.glassTintColor, def.glassEdgeColor, def.glassSpecularColor, rootBlur, rootSat);
            return;
        }

        b.bgColors(
                UiTheme.parseColorSafe(p.optString("bg_top", ""), def.bgTopColor),
                UiTheme.parseColorSafe(p.optString("bg_mid", ""), def.bgMidColor),
                UiTheme.parseColorSafe(p.optString("bg_bottom", ""), def.bgBottomColor)
        );
        b.scrimColors(
                UiTheme.parseColorSafe(p.optString("scrim_top", ""), def.scrimTopColor),
                UiTheme.parseColorSafe(p.optString("scrim_bottom", ""), def.scrimBottomColor)
        );

        int gTint = UiTheme.parseColorSafe(
                firstNonEmpty(p.optString("glass_tint", ""), p.optString("card_bg", "")),
                def.glassTintColor);
        int gEdge = UiTheme.parseColorSafe(
                firstNonEmpty(p.optString("glass_edge", ""), p.optString("card_stroke", "")),
                def.glassEdgeColor);
        int gSpec = UiTheme.parseColorSafe(p.optString("glass_specular", ""), def.glassSpecularColor);
        int blur = clampInt(p.optInt("glass_blur_radius", rootBlur), 0, 14);
        float sat = clampFloat((float) p.optDouble("glass_saturation", rootSat), 0.5f, 2.5f);
        b.glassStyle(gTint, gEdge, gSpec, blur, sat);

        b.inputColors(
                UiTheme.parseColorSafe(p.optString("input_bg", ""), def.inputBgColor),
                UiTheme.parseColorSafe(p.optString("input_stroke", ""), def.inputStrokeColor)
        );
        b.primaryColors(
                UiTheme.parseColorSafe(p.optString("primary_start", ""), def.primaryStartColor),
                UiTheme.parseColorSafe(p.optString("primary_end", ""), def.primaryEndColor),
                UiTheme.parseColorSafe(p.optString("primary_stroke", ""), def.primaryStrokeColor),
                UiTheme.parseColorSafe(p.optString("primary_icon", ""), def.primaryIconColor)
        );
        b.textColors(
                UiTheme.parseColorSafe(p.optString("text_primary", ""), def.textPrimary),
                UiTheme.parseColorSafe(p.optString("text_secondary", ""), def.textSecondary),
                UiTheme.parseColorSafe(p.optString("text_hint", ""), def.textHint),
                UiTheme.parseColorSafe(p.optString("accent_text", ""), def.accentTextColor)
        );
        b.bottomColors(
                UiTheme.parseColorSafe(p.optString("bottom_icon", ""), def.bottomIconColor),
                UiTheme.parseColorSafe(p.optString("bottom_label", ""), def.bottomLabelColor),
                UiTheme.parseColorSafe(p.optString("text_shadow", ""), def.textShadowColor)
        );
    }

    private static String firstNonEmpty(String a, String b) {
        return (a != null && !a.trim().isEmpty()) ? a : b;
    }

    private static JSONObject readJsonSafe(File f) {
        if (f == null || !f.isFile() || f.length() == 0 || f.length() > 512 * 1024) return null;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            String raw = sb.toString().trim();
            if (raw.startsWith("\uFEFF")) raw = raw.substring(1).trim();
            return new JSONObject(raw);
        } catch (Throwable ignored) {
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